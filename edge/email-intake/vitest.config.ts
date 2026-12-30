import { cloudflareTest } from "@cloudflare/vitest-plugin";
import { defineConfig } from "vite-plus";
import { testBindings } from "../shared/test/secrets.ts";

export default defineConfig({
	plugins: [
		cloudflareTest({
			config: true,
			remoteBindings: false,
			miniflare: { bindings: { ...testBindings, MAX_MESSAGE_BYTES: "4096" } },
		}),
	],
	test: { setupFiles: ["../shared/test/setup.ts"] },
});
