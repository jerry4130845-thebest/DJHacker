package com.djhacker.audio;

import java.util.List;
import java.util.UUID;

/** Pure client-tick envelope; never depends on Minecraft or its audio thread. */
public interface ProximityModel {
    enum State { IDLE, START_REQUESTED, PLAYING, ZERO_HOLD, SUSPENDED, MEDIA_FAILED }
    record Target(UUID uuid, double distance) {}
    record Candidate(UUID uuid, double distance, boolean loaded, boolean self, boolean alive,
                     boolean removed, boolean sameLevel, boolean marked) {}
    static List<Target> eligible(List<Candidate> candidates) {
        return candidates.stream().filter(c -> c.uuid() != null && c.loaded() && !c.self() && c.alive()
                && !c.removed() && c.sameLevel() && c.marked() && Double.isFinite(c.distance()) && c.distance() >= 0)
                .map(c -> new Target(c.uuid(), c.distance())).toList();
    }
    record Input(List<Target> eligibleTargets, double dtSeconds, boolean paused, boolean enabled,
                 double volume, double masterVolume, double inner, double outer,
                 double fadeInSeconds, double fadeOutSeconds, long engineGeneration) {
        public Input { eligibleTargets = List.copyOf(eligibleTargets); }
    }
    enum Action { NONE, START, UPDATE_VOLUME, STOP }
    record Decision(State state, Action action, double gain, double instanceVolume) {}
    Decision tick(Input input);
    void clearContext();
    void mediaFailed(long instanceGeneration);
    static ProximityModel create() { return new Envelope(); }
    static double curve(double distance, double inner, double outer) {
        if (!Double.isFinite(distance) || distance < 0 || !Double.isFinite(inner)
                || !Double.isFinite(outer) || inner < 0 || inner >= outer) return 0;
        double u = Math.max(0, Math.min(1, (outer - distance) / (outer - inner)));
        return u * u * (3 - 2 * u);
    }
    static double moveToward(double value, double target, double step) {
        return Math.abs(target - value) <= step ? target : value + Math.copySign(step, target - value);
    }
    final class Envelope implements ProximityModel {
        private double gain, zeroSeconds;
        private boolean owned, failed;
        private long generation = Long.MIN_VALUE;
        @Override public Decision tick(Input in) {
            if (generation != in.engineGeneration()) { clearContext(); generation = in.engineGeneration(); }
            boolean audible = in.enabled() && Double.isFinite(in.volume()) && in.volume() > 0
                    && in.volume() <= 1 && Double.isFinite(in.masterVolume()) && in.masterVolume() > 0;
            if (!audible) { boolean stop = owned; clearContext(); return new Decision(State.SUSPENDED, stop ? Action.STOP : Action.NONE, 0, 0); }
            if (failed) return new Decision(State.MEDIA_FAILED, Action.NONE, 0, 0);
            if (in.paused()) return new Decision(owned ? State.PLAYING : State.IDLE, Action.NONE, gain, in.volume() * gain);
            double nearest = in.eligibleTargets().stream().filter(t -> t.uuid() != null && Double.isFinite(t.distance()) && t.distance() >= 0)
                    .mapToDouble(Target::distance).min().orElse(Double.POSITIVE_INFINITY);
            double q = curve(nearest, in.inner(), in.outer());
            boolean start = !owned && q > 0;
            if (start) { owned = true; zeroSeconds = 0; }
            if (!owned) return new Decision(State.IDLE, Action.NONE, 0, 0);
            double dt = Double.isFinite(in.dtSeconds()) ? Math.max(0, in.dtSeconds()) : 0;
            double seconds = q > gain ? in.fadeInSeconds() : in.fadeOutSeconds();
            double before = gain;
            gain = !Double.isFinite(seconds) || seconds < 0 ? 0 : seconds == 0 ? q : moveToward(gain, q, dt / seconds);
            if (gain < 1e-12) gain = 0;
            if (gain == 0 && q == 0) {
                if (before == 0) zeroSeconds += dt;
                if (zeroSeconds + 1e-12 >= 0.5) { clearContext(); return new Decision(State.IDLE, Action.STOP, 0, 0); }
            } else zeroSeconds = 0;
            return new Decision(start ? State.START_REQUESTED : gain == 0 ? State.ZERO_HOLD : State.PLAYING,
                    start ? Action.START : Action.UPDATE_VOLUME, gain, in.volume() * gain);
        }
        @Override public void clearContext() { gain = 0; zeroSeconds = 0; owned = false; failed = false; }
        @Override public void mediaFailed(long ignored) { owned = false; gain = 0; zeroSeconds = 0; failed = true; }
    }
}
