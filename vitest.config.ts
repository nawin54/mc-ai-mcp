import { defineConfig } from "vitest/config";

export default defineConfig({
  test: { include: ["mcp-server/src/**/*.test.ts", "connector/src/**/*.test.ts"] },
});
