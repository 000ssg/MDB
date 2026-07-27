package ssg.mdb.api;

/** Comparison operator for fragment range search. */
public enum FragmentSearchOp {
    BELOW,            // fragment.max  <  value
    BELOW_OR_EQUAL,   // fragment.max  <= value
    CONTAINING,       // fragment.min  <= value  && value <= fragment.max
    IN_RANGE,         // fragment.min  <= value2 && value1 <= fragment.max  (overlap)
    ABOVE_OR_EQUAL,   // fragment.min  >= value
    ABOVE,            // fragment.min  >  value
    OUT_OF_RANGE      // NOT(IN_RANGE): fragment.max < value1 || fragment.min > value2
}
