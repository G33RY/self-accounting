import { describe, expect, it } from "vite-plus/test";
import { decodeMimeWords } from "../../shared/src/mime-words.ts";

describe("subject decoding for alerts", () => {
	it("decodes quoted-printable and base64 UTF-8 words", () => {
		expect(decodeMimeWords("=?UTF-8?Q?Sz=C3=A1mla_2026/123?=")).toBe("Számla 2026/123");
		expect(decodeMimeWords("=?utf-8?B?w4FGQSBlbMWRbGVn?=")).toBe("ÁFA előleg");
	});

	it("joins adjacent encoded words without the folding whitespace between them", () => {
		expect(decodeMimeWords("=?UTF-8?Q?D=C3=ADjbek=C3=A9r?= =?UTF-8?Q?=C5=91?= ma")).toBe("Díjbekérő ma");
	});

	it("leaves plain text and undecodable words as they are", () => {
		expect(decodeMimeWords("Invoice 42")).toBe("Invoice 42");
		expect(decodeMimeWords("=?x-unknown?Q?abc?=")).toBe("=?x-unknown?Q?abc?=");
	});
});
