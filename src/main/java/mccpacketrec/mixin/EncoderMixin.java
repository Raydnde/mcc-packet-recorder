package mccpacketrec.mixin;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.ChannelHandlerContext;
import mccpacketrec.Rec;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.ProtocolInfo;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Outbound: the bytes the encoder wrote (before compression and encryption). */
@Mixin(PacketEncoder.class)
public class EncoderMixin {
	@Shadow @Final private ProtocolInfo<?> protocolInfo;
	@Unique private static final ThreadLocal<Integer> START = new ThreadLocal<>();

	@Inject(method = "encode(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;Lio/netty/buffer/ByteBuf;)V", at = @At("HEAD"))
	private void rec$head(ChannelHandlerContext ctx, Packet<?> packet, ByteBuf out, CallbackInfo ci) {
		START.set(out.writerIndex());
	}

	@Inject(method = "encode(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;Lio/netty/buffer/ByteBuf;)V", at = @At("RETURN"))
	private void rec$ret(ChannelHandlerContext ctx, Packet<?> packet, ByteBuf out, CallbackInfo ci) {
		Integer s = START.get();
		START.remove();
		if (s == null) {
			return;
		}
		String type = String.valueOf(packet.type().id());
		// Secrets (login key, cookies, plugin secrets) are blanked in Rec.packet.
		Rec.packet(ctx.channel(), "out", protocolInfo.id().id(), type, ByteBufUtil.getBytes(out, s, out.writerIndex() - s), null);
	}
}
