import { execFileSync } from "node:child_process";
import { copyFileSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

const output = fileURLToPath(new URL("../../src/Stikling.Web/wwwroot/lib/three/", import.meta.url));
const build = mkdtempSync(join(tmpdir(), "stikling-three-"));
const run = (command, args) => execFileSync(process.platform === "win32" ? "cmd.exe" : command,
    process.platform === "win32" ? ["/d", "/c", command, ...args] : args, {
    cwd: build, stdio: "inherit"
});

try {
    writeFileSync(join(build, "package.json"), "{}");
    run("npm", ["install", "--ignore-scripts", "--no-audit", "--no-fund", "three@0.180.0"]);
    writeFileSync(join(build, "entry.js"), `export {
        WebGLRenderer, Scene, OrthographicCamera, HemisphereLight, DirectionalLight, PCFSoftShadowMap,
        Vector3, Matrix4, Quaternion, Color, Raycaster, Box3, InstancedMesh, Mesh, LineSegments,
        BoxGeometry, CylinderGeometry, SphereGeometry, PlaneGeometry, BufferGeometry, Float32BufferAttribute,
        MeshStandardMaterial, MeshBasicMaterial, LineBasicMaterial, CanvasTexture, DataTexture,
        SRGBColorSpace, DoubleSide
    } from "three";`);
    run("npx", ["--yes", "esbuild@0.25.12", "entry.js", "--bundle", "--minify", "--format=esm",
        "--legal-comments=none", "--outfile=three.js"]);
    mkdirSync(output, { recursive: true });
    copyFileSync(join(build, "three.js"), join(output, "three.js"));
    copyFileSync(join(build, "node_modules/three/LICENSE"), join(output, "LICENSE"));
} finally {
    rmSync(build, { recursive: true, force: true });
}
