package ssg.mdb.api;

/**
 * A fragment — a chunk of column data for a contiguous range of rows.
 *
 * <p>A fragment may optionally carry {@link StructuredFragmentMeta}. When {@code meta != null}
 * the fragment is a <em>structured fragment</em>: the metadata enables server-side range search
 * without decompressing the data payload.
 *
 * @param id         identifies which fragment this is
 * @param data       the raw bytes (compressed or uncompressed depending on {@link CompressionMode})
 * @param meta       structured metadata, or {@code null} for a plain fragment
 */
public record Fragment(FragmentId id, byte[] data, StructuredFragmentMeta meta) {
    public Fragment {
        if (id == null) throw new IllegalArgumentException("id must not be null");
        if (data == null) throw new IllegalArgumentException("data must not be null");
    }

    public static Fragment uncompressed(FragmentId id, byte[] data) {
        return new Fragment(id, data, null);
    }

    public static Fragment structured(FragmentId id, byte[] data, StructuredFragmentMeta meta) {
        return new Fragment(id, data, meta);
    }

    /** Returns true if this fragment carries structured metadata. */
    public boolean isStructured() { return meta != null; }

    /**
     * Legacy helper: whether the data bytes were pre-compressed by the client.
     * For plain (non-structured) fragments this is determined by the stored bytes and
     * server compression mode — use this only where the legacy boolean flag is needed.
     */
    public boolean compressed() { return false; }
}
