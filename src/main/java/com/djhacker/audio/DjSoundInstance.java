package com.djhacker.audio;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;

/** Client-tick volume only; async media failures publish immutable identifiers to a queue. */
public final class DjSoundInstance extends AbstractSoundInstance implements TickableSoundInstance {
    private boolean stopped;
    private final long id, generation;
    private final Consumer<ClientAudioController.Failure> failures;
    public DjSoundInstance(long id, long generation, Consumer<ClientAudioController.Failure> failures) {
        super(ResourceLocation.fromNamespaceAndPath("djhacker", "big_brother"), SoundSource.MASTER, RandomSource.create());
        this.id = id; this.generation = generation; this.failures = failures;
        relative = true; x = y = z = 0; attenuation = Attenuation.NONE;
        looping = true; delay = 0; pitch = 1; volume = 0;
    }
    public void setControlledVolume(float value) { volume = Float.isFinite(value) ? Math.max(0, Math.min(1, value)) : 0; }
    public void stopOwnedInstance() { stopped = true; }
    @Override public boolean isStopped() { return stopped; }
    @Override public boolean canStartSilent() { return true; }
    @Override public void tick() { /* Fade is advanced exactly once in ClientRuntime, never here. */ }
    @Override public CompletableFuture<AudioStream> getStream(SoundBufferLibrary buffers, Sound sound, boolean loop) {
        try {
            CompletableFuture<AudioStream> future = buffers.getStream(sound.getPath(), loop);
            future.whenComplete((stream, error) -> { if (error != null) publishFailure(); });
            return future;
        } catch (RuntimeException error) {
            publishFailure(); return CompletableFuture.failedFuture(error);
        }
    }
    private void publishFailure() { failures.accept(new ClientAudioController.Failure(id, generation, "djhacker.audio.media_failed")); }
}
