package gd.script.gdcc.backend.c.build;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Unit gate for the [CProcessRegistry] hard contract: mutually exclusive register/cancel,
/// "register after close destroys immediately", one-shot snapshot, and the register/cancel race
/// in which every process must end up exactly one of snapshotted or destroyed.
class CProcessRegistryTest {

    @Test
    void cancelSnapshotsEverythingRegisteredBeforeTheClose() {
        var registry = new CProcessRegistry();
        var first = new FakeProcess(0, "");
        var second = new FakeProcess(0, "");

        registry.register(first);
        registry.register(second);

        assertFalse(registry.isClosed());
        var snapshot = registry.cancelAndSnapshot();
        assertTrue(registry.isClosed());
        assertEquals(List.of(first, second), snapshot);
        assertFalse(first.destroyForciblyCalled(), "snapshot processes are destroyed by the canceller, not by register");
        assertFalse(second.destroyForciblyCalled());
    }

    @Test
    void registerAfterCloseDestroysImmediatelyAndNeverJoinsASnapshot() {
        var registry = new CProcessRegistry();
        var early = new FakeProcess(0, "");
        registry.register(early);
        var snapshot = registry.cancelAndSnapshot();
        assertEquals(List.of(early), snapshot);

        var late = new FakeProcess(0, "", true);
        registry.register(late);

        assertTrue(late.destroyForciblyCalled(), "a closed registry must destroy on register, not enqueue");
        assertFalse(late.isAlive(), "the destroyed blocking process must report itself dead");
        assertEquals(List.of(), registry.cancelAndSnapshot(), "the late process must never reach a later snapshot");
    }

    @Test
    void cancelAndSnapshotIsOneShot() {
        var registry = new CProcessRegistry();
        var process = new FakeProcess(0, "");
        registry.register(process);

        var first = registry.cancelAndSnapshot();
        var second = registry.cancelAndSnapshot();

        assertEquals(List.of(process), first);
        assertTrue(second.isEmpty(), "repeated cancel must not hand the same processes out twice");
        assertTrue(registry.isClosed());
    }

    @Test
    void registerRacingWithCancelLandsExactlyInSnapshotOrDestroyed() throws InterruptedException {
        var phaseAWorkers = 2;
        var phaseBWorkers = 2;
        var processesPerWorker = 100;
        var registry = new CProcessRegistry();
        var phaseAProcesses = Collections.synchronizedList(new ArrayList<FakeProcess>());
        var phaseBProcesses = Collections.synchronizedList(new ArrayList<FakeProcess>());
        var phaseADone = new CountDownLatch(phaseAWorkers);
        var releasePhaseB = new CountDownLatch(1);
        var racing = new ArrayList<FakeProcess>();
        var go = new CountDownLatch(1);
        var ready = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(phaseAWorkers + phaseBWorkers + 1);
        List<Process> snapshot;
        try (executor) {
            for (var w = 0; w < phaseAWorkers; w++) {
                executor.submit(() -> {
                    for (var i = 0; i < processesPerWorker; i++) {
                        var process = new FakeProcess(0, "");
                        phaseAProcesses.add(process);
                        registry.register(process);
                    }
                    phaseADone.countDown();
                });
            }
            for (var w = 0; w < phaseBWorkers; w++) {
                executor.submit(() -> {
                    try {
                        releasePhaseB.await();
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError("phase-B worker interrupted before release", exception);
                    }
                    for (var i = 0; i < processesPerWorker; i++) {
                        var process = new FakeProcess(0, "");
                        phaseBProcesses.add(process);
                        registry.register(process);
                    }
                });
            }

            executor.submit(() -> {
                ready.countDown();
                go.await();
                for (var i = 0; i < processesPerWorker; i++) {
                    var process = new FakeProcess(0, "");
                    racing.add(process);
                    registry.register(process);
                }
                return null;
            });
            try {
                assertTrue(phaseADone.await(30, TimeUnit.SECONDS));
                assertTrue(ready.await(30, TimeUnit.SECONDS));
                go.countDown();
                snapshot = registry.cancelAndSnapshot();
            } finally {
                go.countDown();
                releasePhaseB.countDown();
            }
        }

        assertEquals(processesPerWorker, racing.size());
        for (var process : racing) {
            assertEquals(!process.destroyForciblyCalled(), snapshot.contains(process));
        }
        assertEquals(phaseAWorkers * processesPerWorker + racing.stream().filter(snapshot::contains).count(),
                snapshot.size());
        assertTrue(snapshot.containsAll(phaseAProcesses));
        assertTrue(phaseBProcesses.stream().noneMatch(snapshot::contains));
        assertEquals(phaseBWorkers * processesPerWorker, phaseBProcesses.size());
        assertTrue(phaseBProcesses.stream().allMatch(FakeProcess::destroyForciblyCalled),
                "every phase-B process registered after the close must be destroyed by register");
        assertTrue(phaseAProcesses.stream().noneMatch(FakeProcess::destroyForciblyCalled),
                "phase-A processes belong to the canceller via the snapshot, not to register");
    }
}
