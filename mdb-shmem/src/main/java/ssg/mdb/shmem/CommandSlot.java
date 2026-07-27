package ssg.mdb.shmem;

import ssg.mdb.api.FragmentId;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Java view of one command slot in shared memory.
 */
public final class CommandSlot {

    private final ByteBuffer buf;
    private final int base;

    public CommandSlot(ByteBuffer buf, int slotIndex) {
        this.buf = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        this.base = (int) ShmemLayout.slotOffset(slotIndex);
    }

    public SlotStatus getStatus() { return SlotStatus.fromCode(buf.getInt(base + ShmemLayout.SLOT_STATUS)); }
    public void setStatus(SlotStatus s) { buf.putInt(base + ShmemLayout.SLOT_STATUS, s.code); }

    public CommandType getCommandType() { return CommandType.fromCode(buf.getInt(base + ShmemLayout.SLOT_COMMAND_TYPE)); }
    public void setCommandType(CommandType t) { buf.putInt(base + ShmemLayout.SLOT_COMMAND_TYPE, t.code); }

    public long getDataOffset() { return buf.getLong(base + ShmemLayout.SLOT_DATA_OFFSET); }
    public void setDataOffset(long v) { buf.putLong(base + ShmemLayout.SLOT_DATA_OFFSET, v); }

    public long getDataSize() { return buf.getLong(base + ShmemLayout.SLOT_DATA_SIZE); }
    public void setDataSize(long v) { buf.putLong(base + ShmemLayout.SLOT_DATA_SIZE, v); }

    public long getOriginalSize() { return buf.getLong(base + ShmemLayout.SLOT_ORIGINAL_SIZE); }
    public void setOriginalSize(long v) { buf.putLong(base + ShmemLayout.SLOT_ORIGINAL_SIZE, v); }

    public int getErrorCode() { return buf.getInt(base + ShmemLayout.SLOT_ERROR_CODE); }
    public void setErrorCode(int v) { buf.putInt(base + ShmemLayout.SLOT_ERROR_CODE, v); }

    public boolean getResultBool() { return buf.get(base + ShmemLayout.SLOT_RESULT_BOOL) != 0; }
    public void setResultBool(boolean v) { buf.put(base + ShmemLayout.SLOT_RESULT_BOOL, (byte)(v ? 1 : 0)); }

    public long getFragmentIdValue() { return buf.getLong(base + ShmemLayout.SLOT_FRAGMENT_ID); }
    public void setFragmentIdValue(long v) { buf.putLong(base + ShmemLayout.SLOT_FRAGMENT_ID, v); }

    public int getAlgorithmCode() { return buf.getInt(base + ShmemLayout.SLOT_ALGORITHM); }
    public void setAlgorithmCode(int v) { buf.putInt(base + ShmemLayout.SLOT_ALGORITHM, v); }

    public String getSnapshot() { return readString(ShmemLayout.SLOT_SNAPSHOT); }
    public void setSnapshot(String v) { writeString(ShmemLayout.SLOT_SNAPSHOT, v); }

    public String getTxTarget() { return readString(ShmemLayout.SLOT_TX_TARGET); }
    public void setTxTarget(String v) { writeString(ShmemLayout.SLOT_TX_TARGET, v); }

    public String getNamespace() { return readString(ShmemLayout.SLOT_NAMESPACE); }
    public void setNamespace(String v) { writeString(ShmemLayout.SLOT_NAMESPACE, v); }

    public String getTable() { return readString(ShmemLayout.SLOT_TABLE); }
    public void setTable(String v) { writeString(ShmemLayout.SLOT_TABLE, v); }

    public String getColumn() { return readString(ShmemLayout.SLOT_COLUMN); }
    public void setColumn(String v) { writeString(ShmemLayout.SLOT_COLUMN, v); }

    public FragmentId toFragmentId() {
        return new FragmentId(getSnapshot(), getNamespace(), getTable(), getColumn(), (long) getFragmentIdValue());
    }

    public void writeFragmentId(FragmentId id) {
        setSnapshot(id.snapshot());
        setNamespace(id.namespace());
        setTable(id.table());
        setColumn(id.column());
        setFragmentIdValue(id.fragmentId());
    }

    private String readString(int fieldOffset) {
        int absOffset = base + fieldOffset;
        byte[] bytes = new byte[ShmemLayout.STRING_FIELD_LEN];
        for (int i = 0; i < bytes.length; i++) {
            byte b = buf.get(absOffset + i);
            if (b == 0) return new String(bytes, 0, i, StandardCharsets.UTF_8);
            bytes[i] = b;
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private void writeString(int fieldOffset, String value) {
        int absOffset = base + fieldOffset;
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        int len = Math.min(bytes.length, ShmemLayout.STRING_FIELD_LEN - 1);
        for (int i = 0; i < ShmemLayout.STRING_FIELD_LEN; i++) {
            buf.put(absOffset + i, i < len ? bytes[i] : 0);
        }
    }
}
