import { createScheduledController } from "cloudflare:test";
import { env } from "cloudflare:workers";
import { beforeEach, describe, expect, it } from "vite-plus/test";
import { recordIntake, recordIntakeSequence, recordTelegram } from "../../shared/test/network.ts";
import worker from "../src/index.ts";
import { retryPending, STUCK_ALERTED_AT } from "../src/retry.ts";

const MINUTE = 60_000;
const HOUR = 60 * MINUTE;

/** A point in time `ms` after now: objects stored "now" look that old to a run at that time. */
function later(ms: number): Date {
	return new Date(Date.now() + ms);
}

async function storePending(name: string): Promise<string> {
	const key = `intake/pending/${name}.eml`;
	await env.INTAKE.put(key, `Subject: ${name}\r\n\r\nbody`, {
		httpMetadata: { contentType: "message/rfc822" },
		customMetadata: { envelopeFrom: "vendor@example.test", envelopeTo: "invoices@example.test", receivedAt: "x" },
	});
	return key;
}

async function keysUnder(prefix: string): Promise<Array<string>> {
	return (await env.INTAKE.list({ prefix })).objects.map((object) => object.key);
}

beforeEach(async () => {
	const objects = await env.INTAKE.list();
	await env.INTAKE.delete(objects.objects.map((object) => object.key));
});

describe("scheduled retry of pending intake mail", () => {
	it("runs on the cron trigger and stays quiet when nothing is pending", async () => {
		const deliveries = recordIntake(202);
		const alerts = recordTelegram();

		await worker.scheduled(createScheduledController({ scheduledTime: new Date(), cron: "*/15 * * * *" }), env);

		expect(deliveries).toEqual([]);
		expect(alerts).toEqual([]);
	});

	it("delivers messages older than five minutes with the service token and files them as delivered", async () => {
		const deliveries = recordIntake(202);
		const old = await storePending("2026-12-27T10-00-00.000Z-old");

		const run = await retryPending(env, later(6 * MINUTE));

		expect(run).toEqual({ attempted: 1, delivered: 1, stillPending: 0, newlyStuck: 0 });
		expect(deliveries).toHaveLength(1);
		expect(deliveries[0]!.body).toBe("Subject: 2026-12-27T10-00-00.000Z-old\r\n\r\nbody");
		expect(deliveries[0]!.headers.get("x-envelope-from")).toBe("vendor@example.test");
		expect(deliveries[0]!.headers.get("x-envelope-to")).toBe("invoices@example.test");
		expect(deliveries[0]!.headers.get("cf-access-client-id")).toBe("test-client-id.access");
		expect(deliveries[0]!.headers.get("cf-access-client-secret")).toBe("test-client-secret");
		expect(await keysUnder("intake/delivered/")).toEqual([old.replace("pending", "delivered")]);
		expect(await keysUnder("intake/pending/")).toEqual([]);
	});

	it("leaves messages younger than five minutes to the email handler", async () => {
		const deliveries = recordIntake(202);
		await storePending("fresh");

		const run = await retryPending(env, later(2 * MINUTE));

		expect(run.attempted).toBe(0);
		expect(deliveries).toEqual([]);
		expect(await keysUnder("intake/pending/")).toHaveLength(1);
	});

	it("delivers at most five messages per run, oldest first", async () => {
		const deliveries = recordIntake(202);
		for (let i = 0; i < 7; i++) {
			await storePending(`msg-${i}`);
		}

		const first = await retryPending(env, later(6 * MINUTE));
		expect(first).toMatchObject({ attempted: 5, delivered: 5, stillPending: 2 });
		expect(deliveries.map((request) => request.body.split("\r\n")[0])).toEqual(
			["msg-0", "msg-1", "msg-2", "msg-3", "msg-4"].map((name) => `Subject: ${name}`),
		);

		await retryPending(env, later(21 * MINUTE));
		expect(await keysUnder("intake/pending/")).toEqual([]);
		expect(await keysUnder("intake/delivered/")).toHaveLength(7);
	});

	it("stops the run at the first sign the app is down instead of failing every message", async () => {
		for (const outage of [503, 302, "network-error"] as const) {
			const deliveries = recordIntake(outage);
			await storePending("a");
			await storePending("b");

			const run = await retryPending(env, later(6 * MINUTE));

			expect(run).toMatchObject({ attempted: 1, delivered: 0, stillPending: 2 });
			expect(deliveries).toHaveLength(1);
		}
	});

	it("keeps going past a message the app rejects, so one bad message does not block the queue", async () => {
		const rejected = await storePending("a-rejected");
		await storePending("b-good");
		recordIntakeSequence([422, 202]);

		const run = await retryPending(env, later(6 * MINUTE));

		expect(run).toMatchObject({ attempted: 2, delivered: 1, stillPending: 1 });
		expect(await keysUnder("intake/pending/")).toEqual([rejected]);
	});

	it("tells the owner once about a message pending for more than a day, then never again", async () => {
		recordIntake(422);
		const alerts = recordTelegram();
		const key = await storePending("rejected-by-app");

		await retryPending(env, later(23 * HOUR));
		expect(alerts).toEqual([]);

		const run = await retryPending(env, later(25 * HOUR));
		await retryPending(env, later(25 * HOUR + 15 * MINUTE));
		await retryPending(env, later(49 * HOUR));

		expect(run.newlyStuck).toBe(1);
		expect(alerts).toHaveLength(1);
		expect(alerts[0]).toContain("több mint egy napja nem sikerül átadni");
		expect(alerts[0]).toContain("utolsó hiba: HTTP 422");
		expect(alerts[0]).toContain(key);
		const stored = await env.INTAKE.get(key);
		expect(stored?.customMetadata?.[STUCK_ALERTED_AT]).toBeDefined();
		expect(stored?.customMetadata).toMatchObject({ envelopeFrom: "vendor@example.test" });
		expect(stored?.httpMetadata?.contentType).toBe("message/rfc822");
		expect(await stored?.text()).toBe("Subject: rejected-by-app\r\n\r\nbody");
	});

	it("reports stuck messages even while the app is down, in one message", async () => {
		recordIntake(503);
		const alerts = recordTelegram();
		await storePending("first");
		await storePending("second");

		const run = await retryPending(env, later(25 * HOUR));

		expect(run).toMatchObject({ attempted: 1, newlyStuck: 2 });
		expect(alerts).toHaveLength(1);
		expect(alerts[0]).toContain("2 beérkezett e-mailt");
		expect(alerts[0]).toContain("intake/pending/first.eml");
		expect(alerts[0]).toContain("intake/pending/second.eml");
	});

	it("tries the stuck alert again on the next run when Telegram was unreachable", async () => {
		recordIntake(503);
		const failed = recordTelegram({ failing: true });
		const key = await storePending("stuck");

		const firstRun = await retryPending(env, later(25 * HOUR));
		expect(firstRun.newlyStuck).toBe(0);
		expect(failed).toHaveLength(1);
		expect((await env.INTAKE.head(key))?.customMetadata?.[STUCK_ALERTED_AT]).toBeUndefined();

		const delivered = recordTelegram();
		await retryPending(env, later(25 * HOUR + 15 * MINUTE));
		await retryPending(env, later(25 * HOUR + 30 * MINUTE));
		expect(delivered).toHaveLength(1);
	});

	it("delivers a message that was already reported as stuck once the app accepts it", async () => {
		recordIntake(503);
		recordTelegram();
		await storePending("late");
		await retryPending(env, later(25 * HOUR));

		recordIntake(202);
		const run = await retryPending(env, later(26 * HOUR));

		expect(run).toMatchObject({ delivered: 1, stillPending: 0 });
		expect(await keysUnder("intake/delivered/")).toEqual(["intake/delivered/late.eml"]);
	});
});
