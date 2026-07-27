package ssg.mdb.distributed.api;

/**
 * How nodes discover and connect to each other.
 *
 * <ul>
 *   <li>{@link #DIRECT} — each remote node has an explicit host/port for the master in its
 *       configuration file.</li>
 *   <li>{@link #CLUSTER} — a static cluster configuration lists all node addresses; nodes pick
 *       the master from that list.</li>
 *   <li>{@link #UDP_COORDINATED} — nodes broadcast their presence over UDP multicast;
 *       master election and discovery happen automatically (out of scope for current release).</li>
 * </ul>
 */
public enum ConnectionMode {
    DIRECT,
    CLUSTER,
    UDP_COORDINATED
}
