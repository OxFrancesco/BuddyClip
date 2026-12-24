// Serves the Android app from the site's own address.
//
// A github.com link opens the GitHub app when it is installed. That app passes the link to a small browser window,
// where Brave downloads the whole file and then never saves it (brave/brave-browser#57530).
const APP = "https://github.com/OxFrancesco/BuddyClip/releases/latest/download/BuddyClip.apk";
const PASS_ON = ["content-length", "content-range", "accept-ranges", "etag", "last-modified"];

export default {
  async fetch(request, env) {
    if (new URL(request.url).pathname !== "/BuddyClip.apk") return env.ASSETS.fetch(request);
    if (request.method !== "GET" && request.method !== "HEAD") return new Response(null, { status: 405, headers: { allow: "GET, HEAD" } });

    const ask = new Headers();
    for (const name of ["range", "if-range"]) {
      const value = request.headers.get(name);
      if (value) ask.set(name, value);
    }
    const file = await fetch(APP, { method: request.method, headers: ask }).catch(() => null);
    if (!file || (!file.ok && file.status !== 416)) return new Response("The download isn't available right now. Try again in a minute.", { status: 502 });

    const headers = new Headers({
      "content-type": "application/vnd.android.package-archive",
      "content-disposition": 'attachment; filename="BuddyClip.apk"',
      "cache-control": "no-cache",
    });
    for (const name of PASS_ON) {
      const value = file.headers.get(name);
      if (value) headers.set(name, value);
    }
    return new Response(file.body, { status: file.status, headers });
  },
};
