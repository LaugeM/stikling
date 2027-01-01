# Three.js for the cabinet

Run `node tools/three/build.mjs` from the repository root with Node and npm installed.
The script installs Three.js in a temporary directory and runs esbuild through npx.
It copies the module and its MIT licence into `src/Stikling.Web/wwwroot/lib/three`.
Commit both files when you change the version or the list of exports in the script.
