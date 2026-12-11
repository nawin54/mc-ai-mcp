import { describe, it, expect } from "vitest";
import {
  DEFAULT_DENIED_BLOCKS, DEVELOPMENT_DEFAULT_ACCESS_MODE, loadConfig, parseAccessMode, parseDeniedBlocks,
} from "./config.js";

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

describe("config access mode", () => {
  it("defaults to askeverytime since v0.15.0", () => {
    expect(DEVELOPMENT_DEFAULT_ACCESS_MODE).toBe("askeverytime");
    expect(loadConfig(env()).accessMode).toBe("askeverytime");
  });

  it("parses MC_AI_ACCESS case-insensitively with trim", () => {
    expect(loadConfig(env({ MC_AI_ACCESS: "AskEveryTime" })).accessMode).toBe("askeverytime");
    expect(loadConfig(env({ MC_AI_ACCESS: " autoapprove " })).accessMode).toBe("autoapprove");
    expect(loadConfig(env({ MC_AI_ACCESS: "FULLACCESS" })).accessMode).toBe("fullaccess");
  });

  it("unknown values fall back to the development default", () => {
    expect(parseAccessMode("chaos")).toBeNull();
    expect(parseAccessMode(undefined)).toBeNull();
    expect(loadConfig(env({ MC_AI_ACCESS: "chaos" })).accessMode).toBe("askeverytime");
  });
});
