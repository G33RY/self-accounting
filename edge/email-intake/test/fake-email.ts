/** An inbound message as Email Routing hands it to the Worker, recording what the Worker did. */
export class FakeEmail implements ForwardableEmailMessage {
	readonly headers: Headers;
	readonly raw: ReadableStream<Uint8Array>;
	readonly rawSize: number;
	readonly canBeForwarded = true;
	rejectReason: string | null = null;
	forwardedTo: Array<string> = [];
	private readonly forwardFails: boolean;

	constructor(
		readonly from: string,
		readonly to: string,
		readonly mime: string,
		options: { forwardFails?: boolean; rawSize?: number } = {},
	) {
		const bytes = new TextEncoder().encode(mime);
		this.raw = new ReadableStream<Uint8Array>({
			start(controller) {
				controller.enqueue(bytes);
				controller.close();
			},
		});
		this.rawSize = options.rawSize ?? bytes.byteLength;
		this.headers = new Headers({ subject: /^Subject: (.*)$/m.exec(mime)?.[1] ?? "" });
		this.forwardFails = options.forwardFails ?? false;
	}

	setReject(reason: string): void {
		this.rejectReason = reason;
	}

	async forward(rcptTo: string): Promise<EmailSendResult> {
		if (this.forwardFails) {
			throw new Error("destination address not verified");
		}
		this.forwardedTo.push(rcptTo);
		return { messageId: "<forwarded@test>" };
	}

	reply(): Promise<EmailSendResult> {
		throw new Error("the intake Worker never replies");
	}
}

// Real mail carries non-ASCII subjects as RFC 2047 encoded words; this one reads "Számla 2026/123".
export function invoiceMail(subject = "=?UTF-8?Q?Sz=C3=A1mla_2026/123?="): string {
	return [
		"From: Szállító Kft. <szamlazas@szallito.example>",
		"To: invoices@example.test",
		`Subject: ${subject}`,
		"Content-Type: text/plain; charset=utf-8",
		"",
		"Mellékelten küldjük a számlát.",
		"",
	].join("\r\n");
}
