package mccpacketrec.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.ChannelHandlerContext;
import java.util.List;
import mccpacketrec.Rec;
import net.minecraft.network.PacketDecoder;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Inbound: every frame exactly as it arrived (decompressed and decrypted, never re-serialised). Frames the client
 * fails to decode are recorded too, as type "undecoded" with the error, so nothing the server sent is lost.
 */
@Mixin(PacketDecoder.class)
public class DecoderMixin {
	@Shadow @Final private ProtocolInfo<?> protocolInfo;

	@WrapMethod(method = "decode")
	private void rec$decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out, Operation<Void> original) {
		byte[] raw = ByteBufUtil.getBytes(in, in.readerIndex(), in.readableBytes());
		int before = out.size();
		String state = protocolInfo.id().id();
		try {
			original.call(ctx, in, out);
		} catch (Throwable t) {
			Rec.packet(ctx.channel(), "in", state, "undecoded", raw, String.valueOf(t));
			throw t;
		}
		if (out.size() > before) {
			Object p = out.get(out.size() - 1);
			String type = p instanceof Packet<?> pk ? String.valueOf(pk.type().id()) : p.getClass().getSimpleName();
			Rec.packet(ctx.channel(), "in", state, type, raw, null);
		} else if (raw.length > 0) {
			Rec.packet(ctx.channel(), "in", state, "undecoded", raw, "decoder produced no packet");
		}
	}
}
