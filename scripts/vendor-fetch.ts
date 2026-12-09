/// <reference types="node" />

// Shared steps of the xcframework fetch scripts. Each one downloads a
// pinned zip, checks its sha256, keeps the iOS slices and stamps the result.

import { execFileSync } from "node:child_process";
import * as crypto from "node:crypto";
import * as fs from "node:fs";
import * as os from "node:os";
import * as path from "node:path";

/** Every part a stamp promises. A missing piece means the stamp is a lie. */
export function stampIsCurrent(
  stampPath: string,
  stamp: string,
  xcframeworkDir: string,
  frameworkName: string,
  slices: readonly string[],
): boolean {
  if (!fs.existsSync(stampPath)) return false;
  if (fs.readFileSync(stampPath, "utf8").trim() !== stamp) return false;
  if (!fs.existsSync(path.join(xcframeworkDir, "Info.plist"))) return false;
  return slices.every((slice) =>
    fs.existsSync(
      path.join(
        xcframeworkDir,
        slice,
        `${frameworkName}.framework`,
        frameworkName,
      ),
    ),
  );
}

/** sha256 of a file on disk, streamed so a 700 MB archive never sits in memory. */
function sha256Of(file: string): string {
  const hash = crypto.createHash("sha256");
  const fd = fs.openSync(file, "r");
  const buffer = Buffer.allocUnsafe(8 * 1024 * 1024);
  try {
    for (;;) {
      const read = fs.readSync(fd, buffer, 0, buffer.length, null);
      if (read === 0) break;
      hash.update(buffer.subarray(0, read));
    }
  } finally {
    fs.closeSync(fd);
  }
  return hash.digest("hex");
}

/**
 * Verified archives live here between runs, keyed by sha256. `eas build
 * --local` builds from a fresh git snapshot where `vendors/` (gitignored) is
 * empty, so without this every local build pulls ~700 MB again.
 */
function cacheDir(): string {
  return (
    process.env.CODICTATE_VENDOR_CACHE ??
    path.join(os.homedir(), "Library", "Caches", "codictate-vendor")
  );
}

const ATTEMPTS = 5;

/**
 * Puts the archive at `dest`, verified against `sha256`. Served from the cache
 * when it already holds it; otherwise downloaded with curl, which retries and
 * resumes from the partial file instead of starting over when the connection
 * drops mid-stream (GitHub's release CDN does that on big assets). A digest
 * mismatch deletes the file and throws: an unverified runtime must never reach
 * the build.
 */
export async function downloadVerified(
  log: string,
  url: string,
  sha256: string,
  dest: string,
): Promise<void> {
  const cached = path.join(cacheDir(), `${sha256}-${path.basename(url)}`);
  if (fs.existsSync(cached)) {
    if (sha256Of(cached) === sha256) {
      console.log(`${log} using cached ${cached}`);
      fs.copyFileSync(cached, dest, fs.constants.COPYFILE_FICLONE);
      return;
    }
    fs.rmSync(cached, { force: true });
  }

  fs.mkdirSync(cacheDir(), { recursive: true });
  const partial = `${cached}.part`;
  console.log(`${log} downloading ${url}`);

  for (let attempt = 1; ; attempt += 1) {
    try {
      execFileSync(
        "curl",
        [
          "--fail",
          "--location",
          "--continue-at",
          "-",
          "--retry",
          "3",
          "--retry-all-errors",
          "--no-progress-meter",
          "--output",
          partial,
          url,
        ],
        { stdio: "inherit" },
      );
    } catch (error) {
      if (attempt >= ATTEMPTS) {
        throw new Error(
          `${log} download failed after ${ATTEMPTS} attempts: ${url}\n` +
            `The partial file stays at ${partial}; the next run resumes from it.`,
          { cause: error },
        );
      }
      const size = fs.existsSync(partial) ? fs.statSync(partial).size : 0;
      console.log(
        `${log} attempt ${attempt} failed at ${(size / 1024 / 1024).toFixed(1)} MiB, resuming`,
      );
      continue;
    }

    const digest = sha256Of(partial);
    if (digest === sha256) break;
    fs.rmSync(partial, { force: true });
    if (attempt >= ATTEMPTS) {
      throw new Error(
        `${log} sha256 mismatch for ${url}\n` +
          `  expected ${sha256}\n` +
          `  actual   ${digest}\n` +
          `The pinned asset changed or the download is corrupt. Do not build against it.`,
      );
    }
    console.log(`${log} sha256 mismatch, downloading again from scratch`);
  }

  fs.renameSync(partial, cached);
  fs.copyFileSync(cached, dest, fs.constants.COPYFILE_FICLONE);
  console.log(
    `${log} sha256 verified (${(fs.statSync(dest).size / 1024 / 1024).toFixed(1)} MiB)`,
  );
}

/**
 * Extracts the xcframework's Info.plist and the named slices' frameworks,
 * nothing else, then moves the result to `xcframeworkDir`. Returns the archive
 * path prefix the xcframework sat under, for pulling sibling files.
 */
export function extractSlices(
  log: string,
  zipPath: string,
  stageDir: string,
  frameworkName: string,
  slices: readonly string[],
  xcframeworkDir: string,
): string {
  const marker = `${frameworkName}.xcframework/`;
  const listing = execFileSync("unzip", ["-Z1", zipPath], {
    encoding: "utf8",
    maxBuffer: 64 * 1024 * 1024,
  });
  const entry = listing.split("\n").find((line) => line.includes(marker));
  if (!entry) {
    throw new Error(
      `${log} ${frameworkName}.xcframework not found in ${path.basename(zipPath)}`,
    );
  }
  const prefix = entry.slice(0, entry.indexOf(marker));
  const base = `${prefix}${frameworkName}.xcframework`;

  console.log(`${log} extracting ${slices.join(", ")}`);
  execFileSync(
    "unzip",
    [
      "-q",
      "-o",
      zipPath,
      `${base}/Info.plist`,
      ...slices.map((slice) => `${base}/${slice}/${frameworkName}.framework/*`),
      "-d",
      stageDir,
    ],
    { stdio: "inherit" },
  );

  const staged = path.join(stageDir, base);
  for (const slice of slices) {
    if (
      !fs.existsSync(path.join(staged, slice, `${frameworkName}.framework`))
    ) {
      throw new Error(`${log} archive is missing the ${slice} slice`);
    }
  }
  fs.rmSync(xcframeworkDir, { recursive: true, force: true });
  fs.mkdirSync(path.dirname(xcframeworkDir), { recursive: true });
  fs.cpSync(staged, xcframeworkDir, {
    recursive: true,
    verbatimSymlinks: true,
  });
  return prefix;
}

/**
 * Drops undeclared slices from `AvailableLibraries`. Xcode reads the plist, not
 * the directory listing, and errors on a `LibraryIdentifier` whose folder is
 * absent.
 */
export function pruneInfoPlist(
  log: string,
  xcframeworkDir: string,
  slices: readonly string[],
): void {
  const plistPath = path.join(xcframeworkDir, "Info.plist");
  const raw = execFileSync(
    "plutil",
    ["-convert", "json", "-o", "-", plistPath],
    { encoding: "utf8" },
  );
  const libraries = (JSON.parse(raw).AvailableLibraries ?? []) as {
    LibraryIdentifier?: string;
  }[];
  const kept = new Set<string>(slices);
  for (const slice of slices) {
    if (!libraries.some((lib) => lib.LibraryIdentifier === slice)) {
      throw new Error(`${log} Info.plist does not declare the ${slice} slice`);
    }
  }
  libraries
    .map((lib, index) => ({ index, id: lib.LibraryIdentifier ?? "" }))
    .filter((lib) => !kept.has(lib.id))
    .reverse()
    .forEach((lib) =>
      execFileSync("plutil", [
        "-remove",
        `AvailableLibraries.${lib.index}`,
        plistPath,
      ]),
    );
}
