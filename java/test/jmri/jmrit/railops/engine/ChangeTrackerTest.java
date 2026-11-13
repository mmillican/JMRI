package jmri.jmrit.railops.engine;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import jmri.InstanceManager;
import jmri.jmrit.operations.OperationsTestCase;
import jmri.jmrit.operations.rollingstock.cars.Car;
import jmri.jmrit.operations.rollingstock.cars.CarManager;
import jmri.jmrit.operations.rollingstock.engines.EngineManager;
import jmri.jmrit.railops.jmri.OperationsRoster;
import jmri.jmrit.railops.state.SyncStateStore;
import jmri.jmrit.railops.state.TrackedItem;
import jmri.util.JUnitUtil;
import jmri.util.ThreadingUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class ChangeTrackerTest extends OperationsTestCase {

    private OperationsRoster roster;
    private SyncStateStore store;
    private ChangeTracker tracker;

    @Test
    public void renumberFollowsTheItem() throws Exception {
        Car c = linked("car-1", "1");
        ThreadingUtil.runOnGUI(() -> c.setNumber("5"));

        TrackedItem t = tracked("car-1");
        assertEquals("MVL5", t.getExternalId());
        assertEquals("MVL1", t.getLinkedAs(), "RailOps still has the old ID");

        ThreadingUtil.runOnGUI(() -> c.setRoadName("XYZ"));
        assertEquals("XYZ5", t.getExternalId());
        assertEquals("MVL1", t.getLinkedAs(), "the first old ID is the one RailOps has");

        ThreadingUtil.runOnGUI(() -> {
            c.setRoadName("MVL");
            c.setNumber("1");
        });
        assertEquals("MVL1", t.getExternalId());
        assertFalse(t.isLinkPending(), "back where RailOps has it");
    }

    @Test
    public void unlinkedItemsAreIgnored() throws Exception {
        Car c = roster.createCar("MVL", "7");
        ThreadingUtil.runOnGUI(() -> c.setNumber("8"));
        assertFalse(tracker.hasPending());
        assertTrue(store.getState().getCars().isEmpty());
    }

    @Test
    public void deleteMarksTheLinkedItem() throws Exception {
        Car c = linked("car-1", "1");
        Car kept = linked("car-2", "2");
        Car unlinked = roster.createCar("MVL", "3");
        JUnitUtil.waitFor(() -> watching(unlinked), "new items are watched");

        roster.deleteCar(c);
        roster.deleteCar(unlinked);
        JUnitUtil.waitFor(() -> tracked("car-1").isRemovedInJmri(), "the delete is seen");
        assertFalse(tracked("car-2").isRemovedInJmri());
        assertNotNull(kept);
    }

    @Test
    public void renumberThenDeleteMarksTheRightItem() throws Exception {
        Car c = linked("car-1", "1");
        linked("car-2", "2");
        ThreadingUtil.runOnGUI(() -> c.setNumber("2b"));
        roster.deleteCar(c);
        JUnitUtil.waitFor(() -> tracked("car-1").isRemovedInJmri(), "the delete is seen");
        assertFalse(tracked("car-2").isRemovedInJmri());
    }

    @Test
    public void eventsWaitForTheRunLock() throws Exception {
        Car c = linked("car-1", "1");
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread run = new Thread(() -> {
            store.getRunLock().lock();
            try {
                locked.countDown();
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                store.getRunLock().unlock();
            }
        });
        run.start();
        assertTrue(locked.await(10, TimeUnit.SECONDS));

        ThreadingUtil.runOnGUI(() -> c.setNumber("5"));
        assertTrue(tracker.hasPending());
        assertEquals("MVL1", tracked("car-1").getExternalId(), "not while a run holds the lock");

        release.countDown();
        run.join();
        JUnitUtil.waitFor(() -> "MVL5".equals(tracked("car-1").getExternalId()), "applied after the run");
    }

    @Test
    public void settledFiresOnceJmriIsQuiet() throws Exception {
        Car c = linked("car-1", "1");
        Car other = roster.createCar("MVL", "9");
        tracker.dispose();
        tracker = new ChangeTracker(InstanceManager.getDefault(CarManager.class),
                InstanceManager.getDefault(EngineManager.class), store, 50);
        tracker.start();
        AtomicInteger settled = new AtomicInteger();
        tracker.addPropertyChangeListener(e -> settled.incrementAndGet());

        ThreadingUtil.runOnGUI(() -> other.setMoves(3)); // not a synced field
        ThreadingUtil.runOnGUI(() -> {
            c.setColorName("Blue");
            c.setLength("44");
        });
        JUnitUtil.waitFor(() -> settled.get() == 1, "one settle for both edits");
        JUnitUtil.waitFor(50);
        assertEquals(1, settled.get());
    }

    // ---- fixtures ----

    @BeforeEach
    @Override
    public void setUp() {
        super.setUp();
        roster = new OperationsRoster();
        store = new SyncStateStore();
        tracker = new ChangeTracker(InstanceManager.getDefault(CarManager.class),
                InstanceManager.getDefault(EngineManager.class), store);
        tracker.start();
    }

    @AfterEach
    @Override
    public void tearDown() {
        tracker.dispose();
        super.tearDown();
    }

    private Car linked(String id, String number) throws Exception {
        Car c = roster.createCar("MVL", number);
        store.getState().getCars().put(id, new TrackedItem(c.getId(), Map.of("number", number)));
        JUnitUtil.waitFor(() -> watching(c), "the car is watched");
        return c;
    }

    private boolean watching(Car c) {
        return tracker.isWatching(c);
    }

    private TrackedItem tracked(String id) throws Exception {
        return store.getState().getCars().get(id);
    }
}
