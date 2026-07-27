package ssg.mdb.shmem;

import ssg.mdb.api.FragmentId;
import org.junit.jupiter.api.Test;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import static org.assertj.core.api.Assertions.*;

class ShmemLayoutTest {

    @Test
    void testSlotOffset() {
        assertThat(ShmemLayout.slotOffset(0)).isEqualTo(256);
        assertThat(ShmemLayout.slotOffset(1)).isEqualTo(256 + 512);
    }

    @Test
    void testCommandSlotRoundTrip() {
        var buf = ByteBuffer.allocate(256 + 2 * 512).order(ByteOrder.LITTLE_ENDIAN);
        var slot = new CommandSlot(buf, 0);

        slot.setStatus(SlotStatus.PENDING);
        slot.setCommandType(CommandType.SAVE);
        slot.setDataOffset(1024L);
        slot.setDataSize(4096L);
        var id = new FragmentId("snap1", "home", "calendar", "startDate", 7);
        slot.writeFragmentId(id);

        assertThat(slot.getStatus()).isEqualTo(SlotStatus.PENDING);
        assertThat(slot.getCommandType()).isEqualTo(CommandType.SAVE);
        assertThat(slot.getDataOffset()).isEqualTo(1024L);
        assertThat(slot.getDataSize()).isEqualTo(4096L);
        assertThat(slot.toFragmentId()).isEqualTo(id);
    }

    @Test
    void testStringTruncation() {
        var buf = ByteBuffer.allocate(256 + 512).order(ByteOrder.LITTLE_ENDIAN);
        var slot = new CommandSlot(buf, 0);
        String s63 = "a".repeat(63);
        slot.setNamespace(s63);
        assertThat(slot.getNamespace()).isEqualTo(s63);
    }
}
