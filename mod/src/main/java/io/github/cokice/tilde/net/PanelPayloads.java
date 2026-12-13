package io.github.cokice.tilde.net;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * The AI panel's channel between client and server. Both directions carry one JSON object: the client sends
 * actions ({@code {"action": "ask", "text": ...}}), the server sends events ({@code {"type": "reply", ...}}).
 */
public final class PanelPayloads {
	private PanelPayloads() {
	}

	public record ToServer(String json) implements CustomPacketPayload {
		public static final Type<ToServer> TYPE = new Type<>(Identifier.fromNamespaceAndPath("tilde", "panel_action"));
		public static final StreamCodec<ByteBuf, ToServer> CODEC = ByteBufCodecs.stringUtf8(32767).map(ToServer::new, ToServer::json);

		@Override
		public Type<ToServer> type() {
			return TYPE;
		}
	}

	public record ToClient(String json) implements CustomPacketPayload {
		public static final Type<ToClient> TYPE = new Type<>(Identifier.fromNamespaceAndPath("tilde", "panel_event"));
		public static final StreamCodec<ByteBuf, ToClient> CODEC = ByteBufCodecs.stringUtf8(1 << 20).map(ToClient::new, ToClient::json);

		@Override
		public Type<ToClient> type() {
			return TYPE;
		}
	}
}
