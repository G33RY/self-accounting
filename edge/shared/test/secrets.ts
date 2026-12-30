import { TEST_APP_URL, TEST_BOT_TOKEN } from "./network.ts";

/** Synthetic values for every secret, so tests never read a developer's .dev.vars. */
export const testBindings = {
	APP_URL: TEST_APP_URL,
	ACCESS_CLIENT_ID: "test-client-id.access",
	ACCESS_CLIENT_SECRET: "test-client-secret",
	TELEGRAM_BOT_TOKEN: TEST_BOT_TOKEN,
	TELEGRAM_CHAT_ID: "12345",
	FALLBACK_FORWARD: "fallback@example.test",
};
