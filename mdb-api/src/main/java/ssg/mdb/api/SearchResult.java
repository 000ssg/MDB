package ssg.mdb.api;

import java.util.List;

/**
 * Result of a {@link FragmentStore#searchRows} operation.
 *
 * <p>For synchronous searches ({@code req.async() == false}):
 * <ul>
 *   <li>{@code searchToken} is null</li>
 *   <li>{@code complete} is true</li>
 *   <li>{@code rows} contains all matching rows</li>
 * </ul>
 *
 * <p>For asynchronous searches ({@code req.async() == true}), the initial response:
 * <ul>
 *   <li>{@code searchToken} is a UUID string to poll with {@code CMD_SEARCH_POLL}</li>
 *   <li>{@code complete} is false</li>
 *   <li>{@code rows} is empty</li>
 * </ul>
 * Subsequent poll responses use {@code complete=true} when the search has finished.
 */
public record SearchResult(
    String         searchToken,  // non-null only for async results
    boolean        complete,     // false if async and still running
    List<RowResult> rows
) {
    /** Convenience: create a completed synchronous result. */
    public static SearchResult done(List<RowResult> rows) {
        return new SearchResult(null, true, rows);
    }

    /** Convenience: create the initial async acknowledgement. */
    public static SearchResult asyncPending(String token) {
        return new SearchResult(token, false, List.of());
    }
}
