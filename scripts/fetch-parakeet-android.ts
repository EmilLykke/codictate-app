/// <reference types="node" />

/**
 * Fetch the pinned Android parakeet.cpp (`libcodictate_parakeet.so` and its
 * baseline `_v80` variant per ABI, plus the patched `parakeet_capi.h` the JNI
 * includes) into `vendors/android/`.
 *
 * The zip is our own NDK build of parakeet.cpp with our patches
 * (scripts/build-parakeet-android.sh, docs/adr/0006), published on a vendor-scoped prerelease of this repo and
 * verified against the sha256 pinned in `vendor-manifest.ts`. Run before
 * `expo prebuild --platform android` (`prebuild:android` chains it). Gradle never
 * downloads anything: the module's CMakeLists fails with one clear message when
 * this has not run.
 */

import { execFileSync } from "node:child_process";
import * as fs from "node:fs";
import * as os from "node:os";
import * as path from "node:path";

import {
  ANDROID_ABIS,
  ANDROID_VENDOR_DIR,
  PARAKEET_ANDROID_ARCHIVE,
  PARAKEET_ANDROID_HEADERS,
  PARAKEET_ANDROID_INCLUDE_DIR,
  PARAKEET_ANDROID_LIBRARIES,
  PARAKEET_ANDROID_RELEASE_BASE,
  PARAKEET_ANDROID_STAMP,
  PARAKEET_ANDROID_VENDOR_VERSION_STAMP,
  PARAKEET_VERSION,
} from "./vendor-manifest";
import { downloadVerified } from "./vendor-fetch";

const LOG = "[fetch-parakeet-android]";

const root = path.resolve(__dirname, "..");
const vendor = path.join(root, ANDROID_VENDOR_DIR);
const includeDir = path.join(root, PARAKEET_ANDROID_INCLUDE_DIR);
const stamp = path.join(root, PARAKEET_ANDROID_VENDOR_VERSION_STAMP);

/** Archive paths of everything this script installs, relative to the zip root. */
const libraries = ANDROID_ABIS.flatMap((abi) =>
  PARAKEET_ANDROID_LIBRARIES.map((library) => `${abi}/${library}`),
);
const headers = PARAKEET_ANDROID_HEADERS.map(
  (header) => `include/parakeet/${header}`,
);

/** Every part the stamp promises. A missing piece means the stamp is a lie. */
function isUpToDate(): boolean {
  if (!fs.existsSync(stamp)) return false;
  if (fs.readFileSync(stamp, "utf8").trim() !== PARAKEET_ANDROID_STAMP) {
    return false;
  }
  return [...libraries, ...headers].every((file) =>
    fs.existsSync(path.join(vendor, file)),
  );
}

async function main(): Promise<void> {
  if (isUpToDate()) {
    console.log(
      `${LOG} parakeet.cpp ${PARAKEET_VERSION} already present in ${ANDROID_VENDOR_DIR}/`,
    );
    return;
  }

  fs.mkdirSync(vendor, { recursive: true });
  // Clear the stamp first: an interrupted run must not look complete.
  fs.rmSync(stamp, { force: true });

  const temp = fs.mkdtempSync(
    path.join(os.tmpdir(), "codictate-parakeet-android-"),
  );
  try {
    const zip = path.join(temp, PARAKEET_ANDROID_ARCHIVE.asset);
    await downloadVerified(
      LOG,
      `${PARAKEET_ANDROID_RELEASE_BASE}/${PARAKEET_ANDROID_ARCHIVE.asset}`,
      PARAKEET_ANDROID_ARCHIVE.sha256,
      zip,
    );

    const extract = path.join(temp, "extract");
    console.log(`${LOG} extracting ${ANDROID_ABIS.join(", ")} and headers`);
    execFileSync(
      "unzip",
      ["-q", "-o", zip, ...libraries, ...headers, "-d", extract],
      { stdio: "inherit" },
    );
    for (const file of [...libraries, ...headers]) {
      if (!fs.existsSync(path.join(extract, file))) {
        throw new Error(`${LOG} archive is missing ${file}`);
      }
    }

    // Replace only parakeet.cpp's files: vendors/android/ is shared with the other
    // Android engines' libraries.
    fs.rmSync(includeDir, { recursive: true, force: true });
    for (const file of [...libraries, ...headers]) {
      const dest = path.join(vendor, file);
      fs.mkdirSync(path.dirname(dest), { recursive: true });
      fs.rmSync(dest, { force: true });
      fs.copyFileSync(path.join(extract, file), dest);
    }
    fs.writeFileSync(stamp, `${PARAKEET_ANDROID_STAMP}\n`, "utf8");
  } finally {
    fs.rmSync(temp, { recursive: true, force: true });
  }
  console.log(
    `${LOG} parakeet.cpp ${PARAKEET_VERSION} ready in ${ANDROID_VENDOR_DIR}/`,
  );
}

main().catch((error: unknown) => {
  console.error(error instanceof Error ? error.message : error);
  process.exit(1);
});
