const fs = require("fs");
const path = require("path");
const manifest = path.join(process.cwd(), "android", "app", "src", "main", "AndroidManifest.xml");

if (!fs.existsSync(manifest)) {
  console.error("AndroidManifest.xml not found:", manifest);
  process.exit(1);
}

let xml = fs.readFileSync(manifest, "utf8");

// NiceStream uses Audius and Internet Archive; Download also needs network access.
// INTERNET is an install-time app permission, so it cannot be scoped to one screen.
// Keep network calls inside the Stream and Download features only.
xml = xml.replace(
  /^\s*<uses-permission\b(?=[^>]*android:name=["']android\.permission\.INTERNET["'])[^>]*tools:node=["']remove["'][^>]*\/?>\s*\r?\n?/gm,
  ""
);

if (!/<uses-permission\b(?=[^>]*android:name=["']android\.permission\.INTERNET["'])[^>]*\/?>/m.test(xml)) {
  xml = xml.replace(
    /<manifest\b[^>]*>/,
    (opening) => opening + '\n    <uses-permission android:name="android.permission.INTERNET" />'
  );
}

fs.writeFileSync(manifest, xml);

if (!/<uses-permission\b(?=[^>]*android:name=["']android\.permission\.INTERNET["'])[^>]*\/?>/m.test(xml)) {
  console.error("Could not enable INTERNET permission.");
  process.exit(1);
}
if (/android\.permission\.INTERNET["'][^>]*tools:node=["']remove["']/.test(xml)) {
  console.error("An INTERNET permission removal rule is still present.");
  process.exit(1);
}

console.log("INTERNET permission enabled for NiceStream and Download.");
