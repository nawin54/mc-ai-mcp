import { createHash } from "node:crypto";

/**
 * NBT policy parity with mcai.core.control.NbtOps (v0.15.0): 32KB/32-depth
 * caps, plan allowlist, always-denied keys, fixed structure/jigsaw floor and
 * the content-free audit hash. Contents are never logged.
 */
export const NBT_MAX_BYTES = 32 * 1024;
export const NBT_MAX_DEPTH = 32;
export const NBT_MAX_PLAN_WRITES = 16;

export const NBT_PLAN_ALLOWLIST = new Set([
  "CustomName", "CustomNameVisible", "PersistenceRequired", "NoAI", "Silent", "Invulnerable",
  "Attributes", "Item",
]);

export const NBT_DENIED_KEYS = new Set([
  "Command", "clickEvent", "ClickEvent", "hoverEvent", "HoverEvent", "URL",
  "pages", "filtered_pages", "Trusted", "Lock", "author", "Bukkit.update",
  "Brain", "SpawnData", "entity", "Entities", "UUID", "id",
]);

/** Fixed floor: these block entity ids are denied in every mode. */
export const NBT_FLOOR_DENIED = new Set(["minecraft:structure_block", "minecraft:jigsaw"]);

export function nbtBytes(snbt: string): number {
  return Buffer.byteLength(snbt, "utf8");
}

/** Depth 1 = outer compound; arrays/lists/compounds each add one level. */
export function maxDepth(snbt: string): number {
  let depth = 0;
  let open = 0;
  for (let i = 0; i < snbt.length; i++) {
    const c = snbt[i];
    if (c === '"' || c === "'") {
      i = skipQuoted(snbt, i);
      continue;
    }
    if (c === "{" || c === "[") {
      open++;
      if (open > depth) depth = open;
    } else if (c === "}" || c === "]") {
      if (open > 0) open--;
    }
  }
  return depth;
}

function skipQuoted(s: string, start: number): number {
  const quote = s[start];
  let i = start + 1;
  while (i < s.length) {
    const c = s[i];
    if (c === "\\") {
      i += 2;
      continue;
    }
    if (c === quote) return i;
    i++;
  }
  return s.length - 1;
}

/** Extracts top-level compound keys without a full SNBT parser. */
export function topLevelKeys(snbt: string): Set<string> {
  const s = snbt.trim();
  const keys = new Set<string>();
  if (!s.startsWith("{")) return keys;
  let i = 1;
  while (i < s.length) {
    const c = s[i];
    if (c === "}") break;
    if (c === "," || /\s/.test(c)) {
      i++;
      continue;
    }
    const read = readKey(s, i);
    i = read.next;
    if (!read.key) break;
    keys.add(read.key);
    while (i < s.length && (/\s/.test(s[i]) || s[i] === ":")) i++;
    i = skipValue(s, i);
    while (i < s.length && (/\s/.test(s[i]) || s[i] === ",")) i++;
  }
  return keys;
}

function readKey(s: string, start: number): { key: string; next: number } {
  let i = start;
  if (s[i] === '"' || s[i] === "'") {
    const end = skipQuoted(s, i);
    const raw = s.slice(i + 1, Math.max(i + 1, end));
    return { key: unescape(raw), next: Math.min(s.length, end + 1) };
  }
  let key = "";
  while (i < s.length) {
    const c = s[i];
    if (c === ":" || c === "," || c === "}" || c === "{" || c === "[" || /\s/.test(c)) break;
    key += c;
    i++;
  }
  return { key, next: i };
}

function skipValue(s: string, start: number): number {
  let i = start;
  if (i >= s.length) return s.length;
  const c = s[i];
  if (c === '"' || c === "'") return Math.min(s.length, skipQuoted(s, i) + 1);
  if (c === "{" || c === "[") {
    let open = 0;
    while (i < s.length) {
      const d = s[i];
      if (d === '"' || d === "'") {
        i = skipQuoted(s, i) + 1;
        continue;
      }
      if (d === "{" || d === "[") open++;
      else if (d === "}" || d === "]") {
        open--;
        if (open === 0) return i + 1;
      }
      i++;
    }
    return s.length;
  }
  while (i < s.length) {
    const d = s[i];
    if (d === "," || d === "}") break;
    i++;
  }
  return i;
}

function unescape(raw: string): string {
  if (!raw.includes("\\")) return raw;
  let out = "";
  for (let i = 0; i < raw.length; i++) {
    const c = raw[i];
    if (c === "\\" && i + 1 < raw.length) {
      const next = raw[i + 1];
      out += next === "n" ? "\n" : next === "t" ? "\t" : next;
      i++;
    } else {
      out += c;
    }
  }
  return out;
}

/** Size/syntax/depth validation; throws NBT-coded errors for the tool layer. */
export function validateNbt(snbt: string): void {
  const bytes = nbtBytes(snbt);
  if (bytes === 0) throw Object.assign(new Error("nbt must not be empty"), { code: "schema" });
  if (bytes > NBT_MAX_BYTES) {
    throw Object.assign(new Error(`nbt must be <= ${NBT_MAX_BYTES} bytes (got ${bytes})`), { code: "nbt_too_large" });
  }
  const depth = maxDepth(snbt);
  if (depth > NBT_MAX_DEPTH) {
    throw Object.assign(new Error(`nbt nesting depth must be <= ${NBT_MAX_DEPTH} (got ${depth})`),
      { code: "nbt_too_deep" });
  }
}

/** Always-denied keys (commands/click/selectors/UUID); message or null. */
export function deniedKeyViolation(snbt: string): string | null {
  for (const key of topLevelKeys(snbt)) {
    if (NBT_DENIED_KEYS.has(key)) return `key ${key} is never writable via set_nbt`;
  }
  return null;
}

/** Plan allowlist violation message, or null when every key is allowed. */
export function allowlistViolation(snbt: string): string | null {
  for (const key of topLevelKeys(snbt)) {
    if (!NBT_PLAN_ALLOWLIST.has(key)) {
      return `key ${key} is not on the plan NBT allowlist; use fullaccess for arbitrary NBT`;
    }
  }
  return null;
}

/** True when the block id is denied for NBT writes in every mode. */
export function deniedBlockEntity(blockId: string, deniedBlocks: ReadonlySet<string>): boolean {
  const id = blockId.toLowerCase();
  return NBT_FLOOR_DENIED.has(id) || deniedBlocks.has(id);
}

/** sha256:16 audit hash (content-free at this truncation). */
export function nbtHash(snbt: string): string {
  return "sha256:" + createHash("sha256").update(snbt, "utf8").digest("hex").slice(0, 16);
}

/** Compact audit descriptor: target/bytes/hash/merge only. */
export function summarizeNbtWrite(
  target: { target: "entity" | "block_entity"; uuid?: string; pos?: [number, number, number] },
  snbt: string, merge: boolean,
): string {
  const where = target.uuid ? `entity:${target.uuid}`
    : target.pos ? (target.target === "entity" ? `entity@${target.pos.join(",")}` : `block@${target.pos.join(",")}`)
      : target.target;
  return `target=${where} bytes=${nbtBytes(snbt)} hash=${nbtHash(snbt)} merge=${merge}`;
}
