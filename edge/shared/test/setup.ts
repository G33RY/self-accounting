import { afterAll, afterEach, beforeAll } from "vite-plus/test";
import { network } from "./network.ts";

beforeAll(() => network.enable());
afterEach(() => network.resetHandlers());
afterAll(() => network.disable());
