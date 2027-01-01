import * as T from "../../lib/three/three.js";
import { clamp, shelfBox, lampLine } from "./model.js";
import { cabinetParts, shadeBox } from "./view-3d-parts.js";

const vector = (...args) => new T.Vector3(...args);
const up = vector(0, 0, 1);

function canvasMap(draw) {
    const canvas = document.createElement("canvas");
    canvas.width = canvas.height = 512;
    draw(canvas.getContext("2d"));
    const map = new T.CanvasTexture(canvas);
    map.colorSpace = T.SRGBColorSpace;
    return map;
}

function grain(ctx) {
    let seed = 98224;
    const random = () => (seed = seed * 16807 % 2147483647) / 2147483647;
    ctx.fillStyle = "#eee7df";
    ctx.fillRect(0, 0, 512, 512);
    for (let x = 0; x < 512; x++) {
        ctx.globalAlpha = .1 + .08 * Math.sin(x * .065 + .82 * Math.sin(x * .112));
        ctx.fillStyle = "#542912";
        ctx.fillRect(x, 0, 1, 512);
    }
    for (let i = 0; i < 3600; i++) {
        const x = random() * 512, y = random() * 512, phase = random() * 6.28;
        const length = random() * 190 + 9;
        ctx.globalAlpha = .04 + random() * .15;
        ctx.strokeStyle = i % 4 ? "#45200d" : "#ffffff";
        ctx.lineWidth = .35 + random();
        ctx.beginPath();
        for (let j = 0; j <= 8; j++)
            ctx.lineTo(x + 3 * Math.sin(j / 4 + phase) + Math.sin(y * .014 + j * .6), y + j * length / 8);
        ctx.stroke();
    }
}

function fanFace(ctx) {
    ctx.translate(256, 256);
    ctx.fillStyle = "#303335";
    ctx.fillRect(-256, -256, 512, 512);
    function disc(x, y, radius, color) {
        ctx.fillStyle = color;
        ctx.beginPath();
        ctx.arc(x, y, radius, 0, 2 * Math.PI);
        ctx.fill();
    }
    disc(0, 0, 235, "#101113");
    for (let i = 0; i < 7; i++) {
        ctx.rotate(Math.PI * 2 / 7);
        ctx.fillStyle = "#4d5152";
        ctx.beginPath();
        ctx.moveTo(20, 0);
        ctx.bezierCurveTo(100, -90, 225, -100, 220, 0);
        ctx.quadraticCurveTo(215, 65, 20, 0);
        ctx.fill();
    }
    ctx.resetTransform();
    disc(256, 256, 74, "#242627");
    for (const x of [32, 480]) for (const y of [32, 480]) disc(x, y, 13, "#a2a3a1");
}

function transform(part) {
    const rotation = new T.Quaternion();
    const position = vector(...part.position);
    if (part.aim) {
        const normal = vector(...part.aim);
        if (part.along) {
            const axis = vector();
            axis[part.along] = 1;
            normal.addScaledVector(axis, -normal.dot(axis));
            if (normal.lengthSq() < 1e-8)
                normal.set(0, part.along === "z" ? 1 : 0, part.along === "z" ? 0 : -1);
            normal.normalize();
            rotation.setFromRotationMatrix(new T.Matrix4().makeBasis(axis, vector().crossVectors(normal, axis), normal));
        } else rotation.setFromUnitVectors(up, normal);
        position.addScaledVector(normal, part.offset ?? 0);
    } else rotation.setFromAxisAngle(up, part.angle ?? 0);
    return new T.Matrix4().compose(position, rotation, vector(...part.size));
}

function surfaces(fan) {
    const solid = (color, roughness = .6, metalness = 0) =>
        new T.MeshStandardMaterial({ color, roughness, metalness });
    const pane = (color, opacity) =>
        new T.MeshBasicMaterial({ color, opacity, transparent: true, depthWrite: false });
    return {
        wood: solid(0xffffff), cross: solid(0xffffff), white: solid(0xfafaf8),
        metal: solid(0x36393b, .42, .25), mirror: solid(0xbcc6ca, .12, .32),
        other: solid(0x92928d), channel: solid(0xb3b6b5, .42, .25), hardware: solid(0x948671, .36, .34),
        glass: pane(0x99b9bb, .085), acrylic: pane(0xc9d7e2, .16), edge: pane(0x52847e, .82),
        shelf: pane(0xd3e8e2, .3),
        led: new T.MeshBasicMaterial({ color: 0xfffce5 }),
        fan: new T.MeshStandardMaterial({ map: fan })
    };
}

// The lamps light the inside of the cabinet in Lifelike. Each is a row of points that shine one way, like in light.js, and
// the light gets weaker with the distance. It stays inside the walls and between the shelves nobody can see through.
const MOST_LAMPS = 16;
const lampLight = `
    vec3 lampNormal = inverseTransformDirection(normal, viewMatrix);
    float lampSum = 0.;
    if (all(greaterThan(vPlace, vec3(-.2))) && all(lessThan(vPlace, room + .2))) {
        for (int i = 0; i < lampCount; i++) {
            if (vPlace.z < lampReach[i].x || vPlace.z > lampReach[i].y) continue;
            for (int j = 0; j < 7; j++) {
                vec3 way = mix(lampFrom[i].xyz, lampTo[i].xyz, (float(j) + .5) / 7.) - vPlace;
                float far = dot(way, way) + 12.;
                way = normalize(way);
                lampSum += lampFrom[i].w * max(dot(lampNormal, way), 0.) * max(dot(lampAim[i].xyz, -way) + .12, 0.) / far;
            }
        }
    }
    reflectedLight.directDiffuse += BRDF_Lambert(diffuseColor.rgb) * vec3(1., .94, .84) * min(lampSum, 5.);
`;

function lit(material, lamps) {
    material.onBeforeCompile = shader => {
        Object.assign(shader.uniforms, lamps);
        shader.vertexShader = shader.vertexShader
            .replace("#include <common>", "#include <common>\nvarying vec3 vPlace;")
            .replace("#include <project_vertex>", `#include <project_vertex>
                vec4 place = vec4(transformed, 1.);
                #ifdef USE_INSTANCING
                    place = instanceMatrix * place;
                #endif
                vPlace = (modelMatrix * place).xyz;`);
        shader.fragmentShader = shader.fragmentShader
            .replace("#include <common>", `#include <common>
                varying vec3 vPlace;
                uniform int lampCount;
                uniform vec3 room;
                uniform vec4 lampFrom[${MOST_LAMPS}], lampTo[${MOST_LAMPS}], lampAim[${MOST_LAMPS}], lampReach[${MOST_LAMPS}];`)
            .replace("#include <lights_fragment_end>", "#include <lights_fragment_end>" + lampLight);
    };
    return material;
}

function shadePlane(grid) {
    const { columns, rows, colors } = grid;
    const pixels = new Uint8Array(columns * rows * 4);
    colors.forEach((hex, i) => {
        const rgb = parseInt(hex.slice(1), 16);
        pixels[i * 4] = rgb >> 16;
        pixels[i * 4 + 1] = rgb >> 8;
        pixels[i * 4 + 2] = rgb;
        pixels[i * 4 + 3] = 255;
    });
    const map = new T.DataTexture(pixels, columns, rows);
    map.colorSpace = T.SRGBColorSpace;
    map.needsUpdate = true;
    const mesh = new T.Mesh(new T.PlaneGeometry(), new T.MeshBasicMaterial({
        map, transparent: true, side: T.DoubleSide, forceSinglePass: true
    }));
    mesh.renderOrder = 2;
    return mesh;
}

export function open3d(host, design, options = {}) {
    const canvas = document.createElement("canvas");
    Object.assign(canvas.style, { display: "block", width: "100%", height: "100%", touchAction: "pan-y pinch-zoom" });
    const context = canvas.getContext("webgl2", { alpha: true, antialias: true });
    if (!context) throw new Error("The cabinet view requires WebGL 2.");
    const renderer = new T.WebGLRenderer({ canvas, context, alpha: true, antialias: true });
    host.append(canvas);
    const scene = new T.Scene();
    const camera = new T.OrthographicCamera(-1, 1, 1, -1, .1, 6000);
    camera.up.copy(up);
    const sky = new T.HemisphereLight(0xfffdf7, 0xcac5be, 2);
    sky.position.copy(up);
    const key = new T.DirectionalLight(0xfff7ee, 2);
    const fill = new T.DirectionalLight(0xffffff, .8);
    fill.position.set(1, -2, .4);
    scene.add(sky, key, key.target, fill);
    key.castShadow = true;
    key.shadow.mapSize.set(1024, 1024);
    key.shadow.bias = -.00025;
    key.shadow.normalBias = .08;
    renderer.shadowMap.type = T.PCFSoftShadowMap;
    renderer.shadowMap.autoUpdate = false;

    const wood = canvasMap(grain), horizontal = wood.clone(), fan = canvasMap(fanFace);
    horizontal.center.set(.5, .5);
    horizontal.rotation = Math.PI / 2;
    const materials = surfaces(fan);
    const four = () => ({ value: new Float32Array(MOST_LAMPS * 4) });
    const lamps = { lampCount: { value: 0 }, room: { value: vector() }, lampFrom: four(), lampTo: four(), lampAim: four(), lampReach: four() };
    for (const name of ["wood", "cross", "white", "metal", "mirror", "other"])
        lit(materials[name], lamps);
    const shapes = {
        box: new T.BoxGeometry(), ball: new T.SphereGeometry(.5, 16, 10),
        cylinder: new T.CylinderGeometry(.5, .5, 1, 16).rotateX(Math.PI / 2)
    };
    // The grain runs up both side faces of a board.
    const uv = shapes.box.attributes.uv;
    for (let i = 0; i < 8; i++) uv.setXY(i, uv.getY(i), uv.getX(i));
    const batches = new Map(), grids = new Map();
    const bounds = new T.Box3();
    const lines = new T.LineSegments(new T.BufferGeometry(), new T.LineBasicMaterial());
    const highlight = new T.LineSegments(new T.BufferGeometry(), new T.LineBasicMaterial({ color: 0xff8200 }));
    scene.add(lines, highlight);
    let angle = .36, elevation = .17, pending = 0, pointer, disposed = false;

    function appearance(cabinet) {
        const real = options.look === "lifelike", dark = options.dark;
        const paint = /^#[\da-f]{6}$/i.test(cabinet.color) ? cabinet.color : null;
        const defaults = {
            wood: real ? "#b17b54" : dark ? "#69452f" : "#dbba89",
            metal: "#3b4042", white: real ? "#e4e3df" : "#f4f4ef", other: "#aaa9a1"
        };
        for (const [name, fallback] of Object.entries(defaults))
            materials[name].color.set(name === cabinet.material && paint ? paint : fallback);
        if (real && dark) materials.metal.color.addScalar(.014);
        materials.glass.opacity = dark && real ? .15 : .085;
        materials.cross.color.copy(materials.wood.color);
        for (const [mat, texture] of [[materials.wood, wood], [materials.cross, horizontal]]) {
            const map = real ? texture : null;
            if (mat.map !== map) {
                mat.map = map;
                mat.needsUpdate = true;
            }
        }
        lines.material.color.set(dark ? 0xaaa9a4 : 0x413b32);
        renderer.shadowMap.enabled = real;
        renderer.shadowMap.needsUpdate = real;
        sky.intensity = dark ? 1.74 : 2.1;
        fill.intensity = real ? 1 : .65;
        key.intensity = real ? 1.85 : 1.55;
    }

    function shine(design) {
        const real = options.look === "lifelike", { w, d, h } = design.cabinet.inside;
        const shown = real ? design.lights.slice(0, MOST_LAMPS) : [];
        const solid = design.shelves.filter(shelf => !["glass", "acrylic", "wire"].includes(shelf.kind)).map(shelf => shelfBox(design, shelf));
        lamps.lampCount.value = shown.length;
        lamps.room.value.set(w, d, h);
        shown.forEach((lamp, i) => {
            const { from, to, aim } = lampLine(design, lamp);
            const middle = (from[2] + to[2]) / 2, upright = Math.abs(from[2] - to[2]) > 1;
            const strength = 620 * Math.sqrt((lamp.watts || 20) / 20) * (options.dark ? .8 : 1);
            lamps.lampFrom.value.set([...from, strength], i * 4);
            lamps.lampTo.value.set([...to, 0], i * 4);
            lamps.lampAim.value.set([...aim, 0], i * 4);
            // An upright lamp can stand past a shelf, so nothing stops it
            lamps.lampReach.value.set(upright ? [-1, h + 1, 0, 0] : [
                Math.max(-1, ...solid.filter(box => box.z1 <= middle).map(box => box.z1 - .1)),
                Math.min(h + 1, ...solid.filter(box => box.z0 >= middle).map(box => box.z0 + .1)), 0, 0], i * 4);
        });
    }

    // One draw call per material and shape also keeps the instance ids available for picking.
    function instances(groups) {
        for (const [name, mesh] of batches) {
            if (groups.has(name) && groups.get(name).length <= mesh.instanceMatrix.count) continue;
            scene.remove(mesh);
            mesh.dispose();
            batches.delete(name);
        }
        for (const [name, items] of groups) {
            let mesh = batches.get(name);
            if (!mesh) {
                const [material, shape] = name.split("/");
                mesh = new T.InstancedMesh(shapes[shape], materials[material], items.length);
                mesh.castShadow = mesh.receiveShadow = !mesh.material.transparent;
                batches.set(name, mesh);
                scene.add(mesh);
            }
            if (mesh.count === items.length && items.every(({ matrix, id }, i) =>
                mesh.userData.ids?.[i] === id && mesh.userData.matrices[i].equals(matrix))) continue;
            mesh.userData.matrices = items.map(item => item.matrix);
            mesh.count = items.length;
            mesh.userData.ids = items.map(item => item.id);
            items.forEach((item, i) => mesh.setMatrixAt(i, item.matrix));
            mesh.instanceMatrix.needsUpdate = true;
            mesh.computeBoundingSphere();
        }
    }

    function removeGrid(mesh) {
        scene.remove(mesh);
        mesh.material.map.dispose();
        mesh.material.dispose();
        mesh.geometry.dispose();
    }

    function shade(design) {
        const wanted = new Set();
        for (const grid of options.shades ?? []) {
            const box = shadeBox(design, grid.shelf);
            if (!box || box.y1 <= box.y0 || !grid.columns || !grid.rows) continue;
            wanted.add(grid.shelf);
            let mesh = grids.get(grid.shelf);
            const key = JSON.stringify(grid);
            if (mesh?.userData.key !== key) {
                if (mesh) removeGrid(mesh);
                mesh = shadePlane(grid);
                mesh.userData.key = key;
                mesh.userData.shelf = grid.shelf;
                grids.set(grid.shelf, mesh);
                scene.add(mesh);
            }
            mesh.position.set(box.x1 / 2, (box.y0 + box.y1) / 2, box.z1 + .025);
            mesh.scale.set(box.x1, box.y1 - box.y0, 1);
        }
        for (const [id, mesh] of grids) if (!wanted.has(id)) {
            removeGrid(mesh);
            grids.delete(id);
        }
    }

    function update(next, settings = {}) {
        // Three uploads shadow casters again after advancing its frame counter.
        // Leave those buffers behind when the next frame has no shadow pass.
        if (renderer.shadowMap.enabled && settings.look !== "lifelike") {
            for (const [name, mesh] of batches) if (mesh.castShadow) {
                scene.remove(mesh);
                mesh.dispose();
                batches.delete(name);
            }
        }
        design = next;
        options = settings;
        appearance(next.cabinet);
        shine(next);
        const groups = new Map(), edges = [], selected = [];
        bounds.makeEmpty();
        for (const part of cabinetParts(next, options.doors === "open")) {
            const matrix = transform(part);
            const [w, d, h] = part.size;
            const clear = part.id !== null && options.look === "lifelike" && (part.material === "glass" || part.material === "acrylic");
            const material = clear ? "shelf" : part.material === "wood" && Math.max(w, d) > h ? "cross" : part.material;
            const name = material + "/" + (part.shape ?? "box");
            if (!groups.has(name)) groups.set(name, []);
            groups.get(name).push({ id: part.id, matrix });
            const corners = Array.from({ length: 8 }, (_, i) => {
                const corner = vector((i & 1) - .5, ((i >> 1) & 1) - .5, (i >> 2) - .5).applyMatrix4(matrix);
                bounds.expandByPoint(corner);
                return corner;
            });
            const active = part.id !== null && part.id === options.selected;
            if (!active && (options.look === "lifelike" || part.fine || part.shape === "ball" || part.shape === "cylinder")) continue;
            const target = active ? selected : edges;
            for (const bit of [1, 2, 4]) corners.forEach((point, i) => {
                if (!(i & bit)) target.push(...point, ...corners[i + bit]);
            });
        }
        instances(groups);
        for (const [mesh, points] of [[lines, edges], [highlight, selected]]) {
            const old = mesh.geometry.attributes.position;
            if (old?.array.length === points.length) {
                old.array.set(points);
                old.needsUpdate = true;
                mesh.geometry.boundingSphere = null;
            } else {
                mesh.geometry.dispose();
                mesh.geometry = new T.BufferGeometry();
                mesh.geometry.setAttribute("position", new T.Float32BufferAttribute(points, 3));
            }
            mesh.visible = points.length > 0;
        }
        shade(next);
        const centre = bounds.getCenter(vector());
        const radius = bounds.getSize(vector()).length() / 2;
        key.target.position.copy(centre);
        key.position.copy(centre).addScaledVector(vector(-1, -1.6, 2), radius);
        Object.assign(key.shadow.camera, { left: -radius, right: radius, bottom: -radius, top: radius, far: radius * 5 });
        key.shadow.camera.updateProjectionMatrix();
        invalidate();
    }

    function draw(ratio = Math.min(window.devicePixelRatio, 2)) {
        const width = Math.max(1, host.clientWidth), height = Math.max(1, host.clientHeight);
        if (canvas.width !== Math.floor(width * ratio) || canvas.height !== Math.floor(height * ratio))
            renderer.setSize(width * ratio, height * ratio, false);
        const centre = bounds.getCenter(vector());
        const size = bounds.getSize(vector());
        const x = Math.abs(Math.cos(angle)), y = Math.abs(Math.sin(angle));
        const half = .56 * Math.max((size.x * x + size.y * y) * height / width,
            size.z * Math.cos(elevation) + (size.x * y + size.y * x) * Math.abs(Math.sin(elevation)));
        camera.top = half;
        camera.bottom = -half;
        camera.right = half * width / height;
        camera.left = -camera.right;
        camera.updateProjectionMatrix();
        camera.position.copy(centre).addScaledVector(vector(Math.sin(angle), -Math.cos(angle), Math.tan(elevation)), 2000);
        camera.lookAt(centre);
        renderer.render(scene, camera);
    }

    function invalidate() {
        if (disposed || pending || context.isContextLost()) return;
        pending = requestAnimationFrame(() => {
            pending = 0;
            draw();
        });
    }

    function turn(degrees) {
        angle += degrees * Math.PI / 180;
        invalidate();
    }

    function pick(event) {
        const rect = canvas.getBoundingClientRect();
        const ray = new T.Raycaster();
        ray.setFromCamera({
            x: (event.clientX - rect.left) * 2 / rect.width - 1,
            y: 1 - (event.clientY - rect.top) * 2 / rect.height
        }, camera);
        const hits = ray.intersectObjects([...batches.values(), ...grids.values()], false);
        for (const { object, instanceId } of hits) {
            const id = object.isInstancedMesh ? object.userData.ids[instanceId] : object.userData.shelf;
            if (id !== null) return options.onPick?.(id);
            if (!object.material.transparent) break;
        }
        options.onPick?.(null);
    }

    const events = new AbortController();
    const listen = (name, handler) => canvas.addEventListener(name, handler, { signal: events.signal });
    listen("pointerdown", event => {
        if (!event.isPrimary || event.button !== 0) return;
        canvas.setPointerCapture(event.pointerId);
        pointer = { id: event.pointerId, x: event.clientX, y: event.clientY, angle, elevation };
    });
    listen("pointermove", event => {
        if (pointer?.id !== event.pointerId) return;
        const dx = event.clientX - pointer.x, dy = event.clientY - pointer.y;
        if (!pointer.moved && Math.hypot(dx, dy) < 5) return;
        pointer.moved = true;
        angle = pointer.angle - dx * .009;
        if (event.pointerType === "mouse") elevation = clamp(pointer.elevation + dy * .005, -.08, .74);
        invalidate();
    });
    listen("pointerup", event => {
        if (pointer?.id === event.pointerId && !pointer.moved) pick(event);
    });
    listen("lostpointercapture", event => {
        if (pointer?.id === event.pointerId) pointer = null;
    });
    listen("webglcontextlost", release);
    listen("webglcontextrestored", () => {
        appearance(design.cabinet);
        renderer.shadowMap.needsUpdate = true;
        invalidate();
    });
    const resize = new ResizeObserver(invalidate);
    resize.observe(host);

    async function picture() {
        if (disposed || context.isContextLost()) throw new Error("The cabinet view is unavailable.");
        try {
            scene.background = new T.Color(options.dark ? 0x1c201f : 0xffffff);
            draw(2);
            return new Promise((resolve, reject) => canvas.toBlob(blob =>
                blob ? resolve(blob) : reject(new Error("Could not save the cabinet picture.")), "image/png"));
        } finally {
            scene.background = null;
            draw();
        }
    }

    function dispose() {
        if (disposed) return;
        disposed = true;
        cancelAnimationFrame(pending);
        resize.disconnect();
        events.abort();
        release();
        renderer.dispose();
        renderer.forceContextLoss();
        canvas.remove();
    }

    // Drop the listeners for the old GPU buffers before Three restores the context.
    function release() {
        for (const mesh of grids.values()) {
            mesh.geometry.dispose();
            mesh.material.map.dispose();
            mesh.material.dispose();
        }
        for (const mesh of batches.values()) mesh.dispose();
        for (const mesh of [lines, highlight]) {
            mesh.geometry.dispose();
            mesh.material.dispose();
        }
        for (const resource of [...Object.values(shapes), ...Object.values(materials), wood, horizontal, fan, key.shadow])
            resource.dispose();
    }

    try {
        update(design, options);
    } catch (error) {
        dispose();
        throw error;
    }
    return { update, turn, picture, dispose };
}
