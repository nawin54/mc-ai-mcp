import { describe, it, expect } from "vitest";
import { DEFAULT_DENIED_BLOCKS, loadConfig, parseDeniedBlocks } from "./config.js";

const env = (extra: Record<string, string> = {}): NodeJS.ProcessEnv =>
  ({ MCP_AUTH_TOKENS: "tok", ...extra }) as NodeJS.ProcessEnv;

describe("config denied blocks", () => {
  it("defaults to the three grief-prone ids", () => {
    expect(loadConfig(env()).deniedBlocks).toEqual(DEFAULT_DENIED_BLOCKS);
    expect(parseDeniedBlocks(undefined)).toEqual(DEFAULT_DENIED_BLOCKS);
  });

  it("parses MCP_DENIED_BLOCKS with trim and lowercase", () => {
    expect(loadConfig(env({ MCP_DENIED_BLOCKS: " Minecraft:Bedrock ,minecraft:tnt" })).deniedBlocks)
      .toEqual(["minecraft:bedrock", "minecraft:tnt"]);
  });

  it("an explicitly empty value disables the list", () => {
    expect(loadConfig(env({ MCP_DENIED_BLOCKS: "" })).deniedBlocks).toEqual([]);
    expect(loadConfig(env({ MCP_DENIED_BLOCKS: " , " })).deniedBlocks).toEqual([]);
  });
});
