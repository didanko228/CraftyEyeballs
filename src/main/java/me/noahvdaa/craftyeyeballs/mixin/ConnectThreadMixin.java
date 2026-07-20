package me.noahvdaa.craftyeyeballs.mixin;

import com.mojang.datafixers.util.Pair;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ConnectTimeoutException;
import me.noahvdaa.craftyeyeballs.CraftyEyeballs;
import me.noahvdaa.craftyeyeballs.resolver.CraftyEyeballsResolver;
import me.noahvdaa.craftyeyeballs.resolver.ResolvedServer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.resources.server.ServerPackManager;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.server.network.EventLoopGroupHolder;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

@Mixin(targets = "net/minecraft/client/gui/screens/ConnectScreen$1")
public class ConnectThreadMixin {

    @Final
    @Shadow
    ServerAddress val$hostAndPort;

    @Final
    @Shadow
    Minecraft val$minecraft;

    @Final
    @Shadow
    ServerData val$server;

    @Final
    @Shadow
    ConnectScreen this$0;

    // here be dragons!
    // The code below is a modified copy of Mojang's connection thread implementation.

    /**
     * @author NoahvdAa
     * @reason CraftyEyeballs hijacks the entire connection thread because the changes it makes are too extensive to be done with redirects and injections.
     */
    @Overwrite
    public void run() {
        InetSocketAddress inetSocketAddress = null;

        try {
            if (this$0.aborted) return;

            ResolvedServer resolved = CraftyEyeballsResolver.resolve(val$hostAndPort);
            List<InetSocketAddress> candidates = resolved.candidates().stream()
                    .map((c) -> new InetSocketAddress(c, resolved.port())).toList();
            if (this$0.aborted) return;

            if (candidates.size() == 0) {
                val$minecraft.execute(
                        () -> val$minecraft.gui.setScreen(
                                new DisconnectedScreen(this$0.parent, this$0.connectFailedTitle, ConnectScreen.UNKNOWN_HOST_MESSAGE)
                        )
                );
                return;
            }

            CompletableFuture<Pair<InetSocketAddress, Connection>> ccFuture = new CompletableFuture<>();
            List<Future<?>> futures = new ArrayList<>();
            synchronized (this$0) {
                for (InetSocketAddress candidate : candidates) {
                    if (this$0.aborted) return;

                    CraftyEyeballs.LOGGER.info("Attempting to connect to " + candidate + "...");

                    Connection cc = new Connection(PacketFlow.CLIENTBOUND);
                    cc.setBandwidthLogger(val$minecraft.getDebugOverlay().getBandwidthLogger());
                    ChannelFuture promise = Connection.connect(candidate, EventLoopGroupHolder.remote(val$minecraft.options.useNativeTransport()), cc);

                    CompletableFuture<Void> sleepFuture = CompletableFuture.runAsync(() -> {
                        try {
                            Thread.sleep(CraftyEyeballs.NEXT_CANDIDATE_DELAY);
                        } catch (InterruptedException ignored) {
                        }
                    });
                    promise.addListener((e) -> {
                        if (e.cause() != null) { // if the connection already failed we might aswell skip waiting
                            sleepFuture.complete(null);
                            return;
                        }

                        synchronized (futures) {
                            if (futures.size() == 0) return;
                            CraftyEyeballs.LOGGER.info("Fastest to respond was " + candidate + "!");
                            for (Future<?> future : futures) {
                                if (future == promise) continue;
                                // cancel any other pending connections and sleep tasks
                                future.cancel(true);
                            }
                            futures.clear();
                            ccFuture.complete(Pair.of(candidate, cc));
                        }
                    });
                    futures.add(promise);
                    futures.add(sleepFuture);

                    try {
                        sleepFuture.join();
                    } catch (CancellationException ignored) {
                        break;
                    }
                }
            }
            Pair<InetSocketAddress, Connection> winner;
            try {
                winner = ccFuture.get((candidates.size() * CraftyEyeballs.NEXT_CANDIDATE_DELAY) + CraftyEyeballs.TIMEOUT_DELAY, TimeUnit.MILLISECONDS);
            } catch (Exception e) {
                if (this$0.aborted) return;
                throw new ConnectTimeoutException("connection timed out: no candidates responded in time");
            } finally {
                // clean up old futures
                for (Future<?> future : futures) {
                    future.cancel(true);
                }
            }
            inetSocketAddress = winner.getFirst();
            Connection clientConnection = winner.getSecond();

            synchronized (this$0) {
                if (this$0.aborted) {
                    clientConnection.disconnect(ConnectScreen.ABORT_CONNECTION);
                    return;
                }

                this$0.connection = clientConnection;
                val$minecraft.getDownloadedPackSource()
                        .configureForServerControl(clientConnection, val$server != null ? convertPackStatus(val$server.getResourcePackStatus()) : ServerPackManager.PackPromptStatus.PENDING);
            }

            this$0.connection
                    .initiateServerboundPlayConnection(
                            inetSocketAddress.getHostName(),
                            inetSocketAddress.getPort(),
                            new ClientHandshakePacketListenerImpl(
                                    this$0.connection,
                                    val$minecraft,
                                    val$server,
                                    this$0.parent,
                                    false,
                                    null,
                                    this$0::updateStatus,
                                    new LevelLoadTracker(),
                                    null
                            )
                    );
            this$0.connection.send(new ServerboundHelloPacket(val$minecraft.getUser().getName(), val$minecraft.getUser().getProfileId()));
        } catch (Exception var9) {
            if (this$0.aborted) return;

            Throwable var5 = var9.getCause();
            Exception exception3;
            if (var5 instanceof Exception exception2) {
                exception3 = exception2;
            } else {
                exception3 = var9;
            }

            CraftyEyeballs.LOGGER.error("Couldn't connect to server", var9);
            String string = inetSocketAddress == null
                    ? exception3.getMessage()
                    : exception3.getMessage()
                    .replaceAll(inetSocketAddress.getHostName() + ":" + inetSocketAddress.getPort(), "")
                    .replaceAll(inetSocketAddress.toString(), "");
            val$minecraft.execute(
                    () -> val$minecraft.gui.setScreen(
                            new DisconnectedScreen(
                                    this$0.parent,
                                    this$0.connectFailedTitle,
                                    Component.translatable("disconnect.genericReason", new Object[]{string})
                            )
                    )
            );
        }
    }

    @Shadow
    private static ServerPackManager.PackPromptStatus convertPackStatus(ServerData.ServerPackStatus policy) {
        return null;
    }

}
