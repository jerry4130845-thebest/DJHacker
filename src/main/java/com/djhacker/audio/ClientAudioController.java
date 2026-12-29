package com.djhacker.audio;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/** Sole owner of an active OR in-flight instance. No global stop API is exposed. */
public interface ClientAudioController {
    interface Engine<I> {
        I create(long generation);
        void play(I ownedInstance);
        void stop(I ownedInstance);
        void volume(I ownedInstance, float gain);
        boolean active(I ownedInstance);
    }
    record Failure(long instanceGeneration, long engineGeneration, String messageKey) {}
    void tick(ProximityModel.Input input);
    void clearContext();
    void requestEngineReload(long generation);
    void publishFailure(Failure failure);
    ProximityModel.State state();
    default void retry() {}
    static <I> Owned<I> create(Engine<I> engine) { return new Owned<>(engine); }
    final class Owned<I> implements ClientAudioController {
        private final Engine<I> engine;
        private final ProximityModel model = ProximityModel.create();
        private final ConcurrentLinkedQueue<Failure> failures = new ConcurrentLinkedQueue<>();
        private final AtomicLong reload = new AtomicLong(Long.MIN_VALUE);
        private I instance;
        private long instanceId, generation = Long.MIN_VALUE;
        private int attempts;
        private double age, retryDelay;
        private boolean seenActive, locked, stopping;
        private int stopAttempts;
        private ProximityModel.State state = ProximityModel.State.IDLE;
        public Owned(Engine<I> engine) { this.engine = java.util.Objects.requireNonNull(engine); }
        @Override public void tick(ProximityModel.Input input) {
            long next = Math.max(input.engineGeneration(), reload.get());
            if (next != generation) { stop(); model.clearContext(); generation = next; attempts = 0; locked = false; retryDelay = 0; }
            Failure failure;
            while ((failure = failures.poll()) != null) {
                if (instance != null && failure.instanceGeneration() == instanceId && failure.engineGeneration() == generation) fail();
            }
            if (stopping && !recoverStoppedOwner()) { state = ProximityModel.State.MEDIA_FAILED; return; }
            if (!input.enabled() || !Double.isFinite(input.volume()) || input.volume() <= 0 || input.volume() > 1
                    || !Double.isFinite(input.masterVolume()) || input.masterVolume() <= 0 || input.masterVolume() > 1) {
                stop(); model.clearContext(); state = ProximityModel.State.SUSPENDED; return;
            }
            if (locked) { state = ProximityModel.State.MEDIA_FAILED; return; }
            if (input.paused()) return;
            double dt = Double.isFinite(input.dtSeconds()) ? Math.max(0, input.dtSeconds()) : 0;
            if (retryDelay > 0) { retryDelay = Math.max(0, retryDelay - dt); return; }
            if (instance != null) {
                age += dt;
                boolean active;
                try { active = engine.active(instance); } catch (RuntimeException ex) { fail(); return; }
                seenActive |= active;
                if ((!active && seenActive) || (!active && age >= 2)) { fail(); return; }
            }
            ProximityModel.Decision decision = model.tick(new ProximityModel.Input(input.eligibleTargets(), dt, false,
                    input.enabled(), input.volume(), input.masterVolume(), input.inner(), input.outer(),
                    input.fadeInSeconds(), input.fadeOutSeconds(), generation));
            state = decision.state();
            try {
                if (decision.action() == ProximityModel.Action.STOP) stop();
                else if (decision.action() == ProximityModel.Action.START && instance == null) {
                    instance = engine.create(++instanceId); age = 0; seenActive = false;
                    engine.volume(instance, (float) decision.instanceVolume());
                    engine.play(instance);
                } else if (instance != null && decision.action() == ProximityModel.Action.UPDATE_VOLUME)
                    engine.volume(instance, (float) decision.instanceVolume());
            } catch (RuntimeException ex) { fail(); }
        }
        private void fail() {
            stop(); model.clearContext(); attempts++; retryDelay = 1;
            locked = attempts >= 2; state = ProximityModel.State.MEDIA_FAILED;
        }
        private void stop() {
            if (instance == null) return;
            stopping = true;
            if (stopAttempts >= 2) return; // Conservative permanent quarantine; inactivity is not cancellation.
            try { stopAttempts++; engine.stop(instance); releaseOwner(); }
            catch (RuntimeException ignored) { /* Quarantine the owner; never create a replacement while it may be active. */ }
        }
        private boolean recoverStoppedOwner() {
            if (instance == null) { stopping = false; return true; }
            // isActive(false) may still be an arbitrarily delayed in-flight request. Never use it as a cancellation acknowledgement.
            if (stopAttempts < 2) stop();
            return instance == null;
        }
        private void releaseOwner() { instance = null; stopping = false; stopAttempts = 0; }
        @Override public void clearContext() { stop(); model.clearContext(); state = stopping ? ProximityModel.State.MEDIA_FAILED : ProximityModel.State.IDLE; }
        @Override public void retry() { stop(); model.clearContext(); locked = false; attempts = 0; retryDelay = 0; state = stopping ? ProximityModel.State.MEDIA_FAILED : ProximityModel.State.IDLE; }
        @Override public void requestEngineReload(long value) { reload.accumulateAndGet(value, Math::max); }
        @Override public void publishFailure(Failure failure) { failures.add(failure); }
        @Override public ProximityModel.State state() { return state; }
        public long engineGeneration() { return generation; }
        public long instanceGeneration() { return instanceId; }
    }
}
