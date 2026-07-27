package ssg.mdb.core;

import ssg.mdb.api.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Validates fragment data against column descriptors.
 * Used by the transaction manager during commit.
 */
public final class TypeValidator {

    /**
     * Validate all values in a fragment against the column descriptor.
     *
     * @param fragment      the composed fragment (after partial merge)
     * @param descriptor    the column descriptor
     * @param baseFragment  the base snapshot's fragment (for deleted-row detection); may be null
     * @param failFast      if true, stop at first error
     */
    public List<ValidationError> validateFragment(Fragment fragment,
                                                   ColumnDescriptor descriptor,
                                                   Fragment baseFragment,
                                                   boolean failFast) {
        List<ValidationError> errors = new ArrayList<>();
        if (fragment == null || !fragment.isStructured()) return errors;

        byte[] data = fragment.data();
        boolean variable = descriptor.type() == ColumnType.TEXT
                        || descriptor.type() == ColumnType.BYTE_ARRAY;

        if (variable) {
            validateVariableRows(data, descriptor, baseFragment, failFast, errors,
                                  fragment.id() != null ? fragment.id().toPath() : "");
        } else {
            validateFixedRows(data, descriptor, baseFragment, failFast, errors,
                               fragment.id() != null ? fragment.id().toPath() : "");
        }
        return errors;
    }

    /** Default: fail-fast = true. */
    public List<ValidationError> validateFragment(Fragment fragment,
                                                   ColumnDescriptor descriptor,
                                                   Fragment baseFragment) {
        return validateFragment(fragment, descriptor, baseFragment, true);
    }

    /**
     * Validate reference integrity for REFERENCE-typed columns.
     *
     * @param fragment       fragment being committed
     * @param descriptor     column descriptor (must be REFERENCE type)
     * @param store          fragment store to load referenced fragments from
     * @param targetSnapshot snapshot being merged into
     */
    public List<ValidationError> validateReferences(Fragment fragment,
                                                     ColumnDescriptor descriptor,
                                                     FragmentStore store,
                                                     String targetSnapshot) throws MdbException {
        List<ValidationError> errors = new ArrayList<>();
        if (fragment == null || descriptor.type() != ColumnType.REFERENCE) return errors;
        if (descriptor.referencedNamespace() == null || descriptor.referencedTable() == null) return errors;

        byte[] data = fragment.data();
        int entrySize = 1 + 8; // flag + 8-byte reference
        int count = data.length / entrySize;
        String fragPath = fragment.id() != null ? fragment.id().toPath() : "";

        // Cache loaded referenced fragments
        Map<Long, Fragment> refCache = new HashMap<>();

        for (int i = 0; i < count; i++) {
            int off = i * entrySize;
            byte flag = data[off];
            if (flag != (byte)2) continue;
            byte[] enc = Arrays.copyOfRange(data, off + 1, off + entrySize);
            Object decoded = ColumnValueEncoder.decode(enc, ColumnType.REFERENCE);
            if (!(decoded instanceof Long ref)) continue;

            if (!descriptor.isValidReference(ref)) {
                errors.add(new ValidationError(i, descriptor.name(), fragPath,
                    "Invalid reference value: " + ref));
                continue;
            }
            long referencedFragId = descriptor.decodeFragmentId(ref);
            long referencedRowIdx = descriptor.decodeRowIndex(ref);

            // Load referenced fragment
            Fragment refFrag = refCache.computeIfAbsent(referencedFragId, fid -> {
                try {
                    FragmentId refId = new FragmentId(targetSnapshot,
                        descriptor.referencedNamespace(), descriptor.referencedTable(),
                        "__ref__", fid); // column name not meaningful for ref check
                    // Try to find the fragment; we'll scan column names if needed
                    return null; // simplified: actual ref loading would scan columns
                } catch (Exception e) {
                    return null;
                }
            });

            // If referenced fragment not found, that's a dangling reference
            if (refFrag == null) {
                // Try to load with any known column name (simplified)
                errors.add(new ValidationError(i, descriptor.name(), fragPath,
                    "Dangling reference: fragment " + referencedFragId + " not found in snapshot " + targetSnapshot));
            }
        }
        return errors;
    }

    // ── fixed-size row validation ──────────────────────────────────────────────

    private void validateFixedRows(byte[] data, ColumnDescriptor desc, Fragment baseFragment,
                                    boolean failFast, List<ValidationError> errors, String fragPath) {
        int entrySize = 1 + fixedValueSize(desc.type());
        int count = data.length / entrySize;

        for (int i = 0; i < count; i++) {
            int off = i * entrySize;
            byte flag = data[off];
            if (flag == (byte)0) continue;

            // Check if base has this row as DELETED
            if (baseFragment != null && baseFragment.isStructured()) {
                int baseFlag = baseFragment.meta().rowFlag(i);
                if (baseFlag == StructuredFragmentMeta.FLAG_NO_VALUE) {
                    // Base doesn't have the row — OK for new rows
                } else {
                    // We'd need the base data to check for DELETED — approximation here
                }
            }

            if (flag == (byte)1) {
                if (!desc.nullable()) {
                    errors.add(new ValidationError(i, desc.name(), fragPath,
                        "null not allowed in non-nullable column '" + desc.name() + "'"));
                    if (failFast) return;
                }
                continue;
            }

            // Decode and validate
            byte[] enc = Arrays.copyOfRange(data, off + 1, off + entrySize);
            Object value = ColumnValueEncoder.decode(enc, desc.type());
            List<String> valErrors = validateValue(value, desc);
            for (String msg : valErrors) {
                errors.add(new ValidationError(i, desc.name(), fragPath, msg));
                if (failFast) return;
            }
        }
    }

    // ── variable-size row validation ───────────────────────────────────────────

    private void validateVariableRows(byte[] data, ColumnDescriptor desc, Fragment baseFragment,
                                       boolean failFast, List<ValidationError> errors, String fragPath) {
        if (data.length < 4) return;
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int n = buf.getInt();
        if (n < 0) return;
        int[] offsets = new int[n];
        for (int i = 0; i < n; i++) {
            if (buf.remaining() < 4) return;
            offsets[i] = buf.getInt();
        }
        int entriesBase = 4 + n * 4;

        for (int i = 0; i < n; i++) {
            int absOff = entriesBase + offsets[i];
            if (absOff >= data.length) continue;
            byte flag = data[absOff];
            if (flag == (byte)0) continue;

            if (flag == (byte)1) {
                if (!desc.nullable()) {
                    errors.add(new ValidationError(i, desc.name(), fragPath,
                        "null not allowed in non-nullable column '" + desc.name() + "'"));
                    if (failFast) return;
                }
                continue;
            }

            // Read length + value
            if (absOff + 5 > data.length) continue;
            ByteBuffer eb = ByteBuffer.wrap(data, absOff + 1, data.length - absOff - 1)
                                      .order(ByteOrder.LITTLE_ENDIAN);
            if (eb.remaining() < 4) continue;
            int len = eb.getInt();
            if (len < 0 || eb.remaining() < len) continue;
            byte[] valBytes = new byte[len];
            eb.get(valBytes);
            Object value = ColumnValueEncoder.decode(valBytes, desc.type());

            List<String> valErrors = validateValue(value, desc);
            for (String msg : valErrors) {
                errors.add(new ValidationError(i, desc.name(), fragPath, msg));
                if (failFast) return;
            }
        }
    }

    // ── value-level validation ─────────────────────────────────────────────────

    private List<String> validateValue(Object value, ColumnDescriptor desc) {
        List<String> errors = new ArrayList<>();
        if (value == null) return errors;
        switch (desc.type()) {
            case TEXT -> {
                String s = (String) value;
                if (desc.maxLength() != null && s.length() > desc.maxLength()) {
                    errors.add("TEXT value length " + s.length() + " exceeds maxLength=" + desc.maxLength());
                }
                if (desc.pattern() != null && !Pattern.matches(desc.pattern(), s)) {
                    errors.add("TEXT value '" + s + "' does not match pattern '" + desc.pattern() + "'");
                }
            }
            case BYTE, INT, LONG, DOUBLE -> {
                Number n = (Number) value;
                double d = n.doubleValue();
                if (desc.minValue() != null && d < desc.minValue().doubleValue()) {
                    errors.add("Value " + d + " is below minValue=" + desc.minValue());
                }
                if (desc.maxValue() != null && d > desc.maxValue().doubleValue()) {
                    errors.add("Value " + d + " is above maxValue=" + desc.maxValue());
                }
            }
            case REFERENCE -> {
                if (value instanceof Long ref && !desc.isValidReference(ref)) {
                    errors.add("Invalid reference value: " + ref);
                }
            }
            case BYTE_ARRAY -> {
                if (desc.maxBytes() != null && ((byte[]) value).length > desc.maxBytes()) {
                    errors.add("BYTE_ARRAY length " + ((byte[]) value).length
                        + " exceeds maxBytes=" + desc.maxBytes());
                }
            }
            default -> {} // BOOLEAN, CHAR — no additional checks
        }
        return errors;
    }

    private int fixedValueSize(ColumnType type) {
        return switch (type) {
            case BOOLEAN -> 1;
            case BYTE -> 1;
            case CHAR -> 2;
            case INT -> 4;
            case LONG, DOUBLE, REFERENCE -> 8;
            default -> 8;
        };
    }

    /** Validation error record. */
    public record ValidationError(long rowIndex, String columnName, String fragmentPath, String message) {
        /** Convert to API record. */
        public ValidationReport.ValidationError toReportError() {
            return new ValidationReport.ValidationError(rowIndex, columnName, fragmentPath, message);
        }
    }
}
