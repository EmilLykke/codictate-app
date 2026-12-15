/// <reference types="node" />

/**
 * Fetch the pinned Android crispasr (`libcodictate_crispasr.so` and its baseline
 * `_v80` variant per ABI, plus the headers the JNI includes) into
 * `vendors/android/`.
 *
 * The zip is our own NDK build of crispasr (scripts/build-crispasr-android.sh,
 * docs/adr/0006), published on a vendor-scoped prerelease of this repo and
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
  CRISPASR_ANDROID_ARCHIVE,
  CRISPASR_ANDROID_HEADERS,
  CRISPASR_ANDROID_INCLUDE_DIR,
  CRISPASR_ANDROID_LIBRARIES,
  CRISPASR_ANDROID_RELEASE_BASE,
  CRISPASR_ANDROID_STAMP,
  CRISPASR_ANDROID_VENDOR_VERSION_STAMP,
  CRISPASR_VERSION,
} from "./vendor-manifest";
import { downloadVerified } from "./vendor-fetch";

const LOG = "[fetch-crispasr-android]";

const root = path.resolve(__dirname, "..");
const vendor = path.join(root, ANDROID_VENDOR_DIR);
const includeDir = path.join(root, CRISPASR_ANDROID_INCLUDE_DIR);
const stamp = path.join(root, CRISPASR_ANDROID_VENDOR_VERSION_STAMP);

/** Archive paths of everything this script installs, relative to the zip root. */
const libraries = ANDROID_ABIS.flatMap((abi) =>
  CRISPASR_ANDROID_LIBRARIES.map((library) => `${abi}/${library}`),
);
const headers = CRISPASR_ANDROID_HEADERS.map(
  (header) => `include/crispasr/${header}`,
);

/** Every part the stamp promises. A missing piece means the stamp is a lie. */
function isUpToDate(): boolean {
  if (!fs.existsSync(stamp)) return false;
  if (fs.readFileSync(stamp, "utf8").trim() !== CRISPASR_ANDROID_STAMP) {
    return false;
  }
  return [...libraries, ...headers].every((file) =>
    fs.existsSync(path.join(vendor, file)),
  );
}

async function main(): Promise<void> {
  if (isUpToDate()) {
    console.log(
      `${LOG} crispasr ${CRISPASR_VERSION} already present in ${ANDROID_VENDOR_DIR}/`,
    );
    return;
  }

  fs.mkdirSync(vendor, { recursive: true });
  // Clear the stamp first: an interrupted run must not look complete.
  fs.rmSync(stamp, { force: true });

  const temp = fs.mkdtempSync(
    path.join(os.tmpdir(), "codictate-crispasr-android-"),
  );
  try {
    const zip = path.join(temp, CRISPASR_ANDROID_ARCHIVE.asset);
    await downloadVerified(
      LOG,
      `${CRISPASR_ANDROID_RELEASE_BASE}/${CRISPASR_ANDROID_ARCHIVE.asset}`,
      CRISPASR_ANDROID_ARCHIVE.sha256,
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

    // Replace only crispasr's files: vendors/android/ is shared with the other
    // Android engines' libraries.
    fs.rmSync(includeDir, { recursive: true, force: true });
    for (const file of [...libraries, ...headers]) {
      const dest = path.join(vendor, file);
      fs.mkdirSync(path.dirname(dest), { recursive: true });
      fs.rmSync(dest, { force: true });
      fs.copyFileSync(path.join(extract, file), dest);
    }
    fs.writeFileSync(stamp, `${CRISPASR_ANDROID_STAMP}\n`, "utf8");
  } finally {
    fs.rmSync(temp, { recursive: true, force: true });
  }
  console.log(
    `${LOG} crispasr ${CRISPASR_VERSION} ready in ${ANDROID_VENDOR_DIR}/`,
  );
}

main().catch((error: unknown) => {
  console.error(error instanceof Error ? error.message : error);
  process.exit(1);
});
