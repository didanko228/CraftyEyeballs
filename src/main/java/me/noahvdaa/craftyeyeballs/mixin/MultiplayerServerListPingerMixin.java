package me.noahvdaa.craftyeyeballs.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import me.noahvdaa.craftyeyeballs.resolver.CraftyEyeballsResolver;
import me.noahvdaa.craftyeyeballs.resolver.ResolvedServer;
import me.noahvdaa.craftyeyeballs.util.HappyEyeballRunnable;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.ServerStatusPinger;
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerNameResolver;
import net.minecraft.server.network.EventLoopGroupHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.Optional;

@Mixin(ServerStatusPinger.class)
public class MultiplayerServerListPingerMixin {

    @Redirect(at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/resolver/ServerNameResolver;resolveAddress(Lnet/minecraft/client/multiplayer/resolver/ServerAddress;)Ljava/util/Optional;"), method = "pingServer(Lnet/minecraft/client/multiplayer/ServerData;Ljava/lang/Runnable;Ljava/lang/Runnable;Lnet/minecraft/server/network/EventLoopGroupHolder;)V", allow = 1)
    public Optional<ResolvedServerAddress> add(ServerNameResolver instance, ServerAddress address) {
        // prevent unnecessary lookup
        return Optional.empty();
    }

    @Inject(method = "pingServer(Lnet/minecraft/client/multiplayer/ServerData;Ljava/lang/Runnable;Ljava/lang/Runnable;Lnet/minecraft/server/network/EventLoopGroupHolder;)V", at = @At(value = "INVOKE", target = "Ljava/util/Optional;isEmpty()Z", shift = At.Shift.BEFORE), locals = LocalCapture.CAPTURE_FAILHARD, cancellable = true)
    public void injected(ServerData entry, Runnable saver, Runnable pingCallback, EventLoopGroupHolder eventLoopGroupHolder, CallbackInfo ci, ServerAddress serverAddress, @Local LocalRef<Optional<InetSocketAddress>> ref) throws UnknownHostException {
        // we hijack the runnable to store ip addresses
        if (!(saver instanceof HappyEyeballRunnable her)) {
            ci.cancel();

            ResolvedServer resolved = CraftyEyeballsResolver.resolve(serverAddress);
            ServerStatusPinger that = (ServerStatusPinger) (Object) this;

            if (resolved.address6() == null && resolved.address4() == null) {
                // just give up at this point
                that.onPingFailed(ConnectScreen.UNKNOWN_HOST_MESSAGE, entry);
                return;
            }

            // Pings aren't performed parallel, so if a server has functioning V4 but a timing out V6, it'll take until
            // the v6 times out before the v4 is pinged. That is a very weird edge case tho, so I'm completely fine with that.

            try {
                if (resolved.address6() != null) {
                    that.pingServer(entry, new HappyEyeballRunnable(saver, new InetSocketAddress(resolved.address6(), resolved.port())), pingCallback, eventLoopGroupHolder);
                    return;
                }
            } catch (Exception e) {
                if (resolved.address4() == null) throw e; // nothing else to try
            }

            if (resolved.address4() != null) {
                that.pingServer(entry, new HappyEyeballRunnable(saver, new InetSocketAddress(resolved.address4(), resolved.port())), pingCallback, eventLoopGroupHolder);
                return;
            }

            // todo maybe we could show like a cool v6 enabled icon? make it opt in of course, but kinda like the forge
            // checkmark meets SixIndicator. PRs welcome!

            return;
        }

        ref.set(Optional.ofNullable(her.address()));
    }

}
