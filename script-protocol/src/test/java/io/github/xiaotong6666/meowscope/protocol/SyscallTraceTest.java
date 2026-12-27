package io.github.xiaotong6666.meowscope.protocol;

import static org.junit.Assert.*;

import org.junit.Test;

public class SyscallTraceTest {
    private static SyscallTrace.Event event(String time, String body) {
        return SyscallTrace.parse("demo-upload-1203 ( 1200) [001] ...1 " + time + ": " + body);
    }

    @Test
    public void unsignedArgumentsAndNegativeKernelResult() {
        var e = event("14.123456789", "sys_enter: NR 228 (ffffffffffffffff, 2, 0, 0, 0, 0)");
        assertNotNull(e);
        assertEquals(1203, e.tid);
        assertEquals(14_123456789L, e.nanos);
        assertEquals(-1, e.arguments[0]);
        var pairs = new SyscallTrace.Pairs();
        assertNull(pairs.accept("1203:1000", e));
        var p = pairs.accept("1203:1000", event("14.123457", "sys_exit: NR 228 = -22"));
        assertEquals("PAIRED", p.status);
        assertEquals(-22, p.exit.result);
        assertEquals(211, p.exit.nanos - p.enter.nanos);
    }

    @Test
    public void reusedPidCannotPairOldEntry() {
        var pairs = new SyscallTrace.Pairs();
        pairs.accept("1203:1000", event("1.000001", "sys_enter: NR 62 (1, 0, 0, 0, 0, 0)"));
        var p = pairs.accept("1203:2000", event("2.000001", "sys_exit: NR 62 = 0"));
        assertEquals("UNMATCHED_EXIT", p.status);
        pairs.retire("1203:1000");
        assertEquals(0, pairs.pending());
        assertEquals(2, pairs.unmatched);
    }

    @Test
    public void lossAndMismatchedNumbersNeverInventPairs() {
        var pairs = new SyscallTrace.Pairs();
        var e = event("1.000001", "sys_enter: NR 62 (1, 0, 0, 0, 0, 0)");
        pairs.accept("t", e);
        pairs.lost();
        assertEquals("UNMATCHED_EXIT", pairs.accept("t", event("2.000001", "sys_exit: NR 62 = 0")).status);
        pairs.accept("t", e);
        assertEquals("UNMATCHED_EXIT", pairs.accept("t", event("2.000001", "sys_exit: NR 63 = 0")).status);
        pairs.accept("t", e);
        assertEquals("CLOCK_ORDER", pairs.accept("t", event("0.000001", "sys_exit: NR 62 = 0")).status);
    }

    @Test
    public void forkExitAndMalformedLines() {
        var fork = event("2.1", "sched_process_fork: comm=demo-upload pid=1203 child_comm=demo-upload child_pid=1204");
        assertNotNull(fork);
        assertEquals(1204, fork.child);
        assertNotNull(event("2.2", "sched_process_exit: comm=demo-upload pid=1203 prio=120 group_dead=false"));
        assertNull(event("2.2", "sys_enter: NR 62 (1, 2)"));
        assertNull(event("2.2", "sys_exit: NR 62 = forged"));
        assertNull(event("2.1234567890", "sys_exit: NR 62 = 0"));
        assertNull(SyscallTrace.parse("CPU:0 [LOST 2 EVENTS]"));
    }
}
