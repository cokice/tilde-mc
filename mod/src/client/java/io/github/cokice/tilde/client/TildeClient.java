package io.github.cokice.tilde.client;

import io.github.cokice.tilde.ClientHooks;
import io.github.cokice.tilde.client.panel.PanelClient;
import net.fabricmc.api.ClientModInitializer;

public class TildeClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		ClientHooks.Holder.set(new ClientCommandHooks());
		PanelClient.register();
	}
}
