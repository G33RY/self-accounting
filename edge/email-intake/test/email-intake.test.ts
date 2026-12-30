import { env } from "cloudflare:workers";
import { beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { recordIntake, recordIntakeSequence, recordTelegram } from "../../shared/test/network.ts";
import worker from "../src/index.ts";
import { retryPending } from "../src/retry.ts";
import { FakeEmail, invoiceMail } from "./fake-email.ts";

async function receive(message: FakeEmail): Promise<void> {
	await worker.email(message, env);
}

async function keysUnder(prefix: string): Promise<Array<string>> {
	const listing = await env.INTAKE.list({ prefix });
	return listing.objects.map((object) => object.key);
}

function incoming(options: { rawSize?: number; forwardFails?: boolean } = {}): FakeEmail {
	return new FakeEmail("szamlazas@szallito.example", "invoices@example.test", invoiceMail(), options);
}

beforeEach(async () => {
	const existing = await env.INTAKE.list();
	await env.INTAKE.delete(existing.objects.map((object) => object.key));
	vi.restoreAllMocks();
});

describe("email intake", () => {
	it("hands the raw message to the app with the service token and envelope, then files it as delivered", async () => {
		const deliveries = recordIntake(202);
		const alerts = recordTelegram();

		await receive(incoming());

		expect(deliveries).toHaveLength(1);
		const delivered = deliveries[0]!;
		expect(delivered.body).toBe(invoiceMail());
		expect(delivered.headers.get("content-type")).toBe("message/rfc822");
		expect(delivered.headers.get("x-envelope-from")).toBe("szamlazas@szallito.example");
		expect(delivered.headers.get("x-envelope-to")).toBe("invoices@example.test");
		expect(delivered.headers.get("cf-access-client-id")).toBe("test-client-id.access");
		expect(delivered.headers.get("cf-access-client-secret")).toBe("test-client-secret");
		expect(await keysUnder("intake/pending/")).toEqual([]);
		const deliveredKeys = await keysUnder("intake/delivered/");
		expect(deliveredKeys).toHaveLength(1);
		const stored = await env.INTAKE.get(deliveredKeys[0]!);
		expect(await stored?.text()).toBe(invoiceMail());
		expect(alerts).toEqual([]);
	});

	it("sends the intake key as the Idempotency-Key, the same one again when the delivery is retried", async () => {
		const deliveries = recordIntakeSequence([503, 202]);

		await receive(incoming());
		const pending = await keysUnder("intake/pending/");
		const run = await retryPending(env, new Date(Date.now() + 6 * 60_000));

		expect(run.delivered).toBe(1);
		expect(deliveries).toHaveLength(2);
		const [first, retried] = deliveries.map((delivery) => delivery.headers.get("idempotency-key"));
		expect(first).toBeTruthy();
		expect(retried).toBe(first);
		expect(first).toBe(deliveries[0]!.headers.get("x-intake-key"));
		expect(await keysUnder("intake/delivered/")).toEqual(pending.map((key) => key.replace("pending", "delivered")));
	});

	it("keeps the message pending, without an alert, when the app answers 503", async () => {
		recordIntake(503);
		const alerts = recordTelegram();

		await receive(incoming());

		const pending = await keysUnder("intake/pending/");
		expect(pending).toHaveLength(1);
		const stored = await env.INTAKE.get(pending[0]!);
		expect(await stored?.text()).toBe(invoiceMail());
		expect(stored?.customMetadata).toMatchObject({
			envelopeFrom: "szamlazas@szallito.example",
			envelopeTo: "invoices@example.test",
		});
		expect(alerts).toEqual([]);
	});

	it("keeps the message pending when the app cannot be reached at all", async () => {
		recordIntake("network-error");

		await receive(incoming());

		expect(await keysUnder("intake/pending/")).toHaveLength(1);
	});

	it("treats a Cloudflare Access login redirect as a failed delivery, not a success", async () => {
		recordIntake(302, { location: "https://team.cloudflareaccess.com/login" });

		await receive(incoming());

		expect(await keysUnder("intake/pending/")).toHaveLength(1);
		expect(await keysUnder("intake/delivered/")).toEqual([]);
	});

	it("forwards to the fallback address and alerts when R2 cannot store the message", async () => {
		vi.spyOn(env.INTAKE, "put").mockRejectedValue(new Error("R2 unavailable"));
		const alerts = recordTelegram();
		const message = incoming();

		await receive(message);

		expect(message.forwardedTo).toEqual(["fallback@example.test"]);
		expect(message.rejectReason).toBeNull();
		expect(alerts).toHaveLength(1);
		expect(alerts[0]).toContain("tartalék címre továbbítottam");
		expect(alerts[0]).toContain("R2 unavailable");
	});

	it("fails the delivery back to the sender when neither R2 nor the fallback forward works", async () => {
		vi.spyOn(env.INTAKE, "put").mockRejectedValue(new Error("R2 unavailable"));
		const alerts = recordTelegram();

		await expect(receive(incoming({ forwardFails: true }))).rejects.toThrow("destination address not verified");

		expect(alerts).toHaveLength(1);
		expect(alerts[0]).toContain("sem a tartalék címre továbbítani nem sikerült");
	});

	it("rejects an oversized message with a clear reason, stores nothing and tells the owner", async () => {
		const alerts = recordTelegram();
		const message = incoming({ rawSize: 5 * 1024 * 1024 });

		await receive(message);

		expect(message.rejectReason).toContain("Message too large for invoice intake: 5.0 MB");
		expect(message.rejectReason).toContain("túl nagy");
		expect(await keysUnder("intake/")).toEqual([]);
		expect(alerts).toHaveLength(1);
		expect(alerts[0]).toContain("túl nagy e-mailt");
	});
});
