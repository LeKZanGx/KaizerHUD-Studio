/* ========================================
   KaizerHUD Studio — J2B Pure WebGL Orthographic Icon Renderer & 3D Orbit Preview
   - True orthographic projection matching Minecraft GUI display transforms
   - Hardware Z-buffer + alpha cutout + full element rotation/rescale + face UV rotation
   - Tight alpha-bounding-box auto-crop + padding -> transparent PNG
   - Zero external 3D library overhead and explicit GPU resource disposal
   ======================================== */
(function () {
    'use strict';

    const DEG = Math.PI / 180;
    const FACE_CORNERS = {
        north: [1, 0, 3, 2], // -Z
        south: [4, 5, 6, 7], // +Z
        west:  [0, 4, 7, 3], // -X
        east:  [5, 1, 2, 6], // +X
        up:    [7, 6, 2, 3], // +Y
        down:  [0, 1, 5, 4], // -Y
    };

    const VS_SRC = `
      attribute vec3 aPos;
      attribute vec2 aUv;
      attribute float aShade;
      uniform float uScale;
      uniform float uAspectX;
      uniform vec2 uCenter;
      uniform vec2 uUvFrame;
      varying vec2 vUv;
      varying float vShade;
      void main() {
        vUv = vec2(aUv.x, aUv.y * uUvFrame.x + uUvFrame.y);
        vShade = aShade;
        gl_Position = vec4((aPos.x - uCenter.x) * uScale * uAspectX, (aPos.y - uCenter.y) * uScale, -aPos.z * 0.004, 1.0);
      }
    `;

    const FS_SRC = `
      precision mediump float;
      uniform sampler2D uTex;
      varying vec2 vUv;
      varying float vShade;
      void main() {
        vec4 c = texture2D(uTex, vUv);
        if (c.a < 0.05) discard;
        gl_FragColor = vec4(c.rgb * vShade, c.a);
      }
    `;

    function rotX(p, a) {
        if (!a) return p;
        const c = Math.cos(a), s = Math.sin(a);
        return [p[0], p[1] * c - p[2] * s, p[1] * s + p[2] * c];
    }
    function rotY(p, a) {
        if (!a) return p;
        const c = Math.cos(a), s = Math.sin(a);
        return [p[0] * c + p[2] * s, p[1], -p[0] * s + p[2] * c];
    }
    function rotZ(p, a) {
        if (!a) return p;
        const c = Math.cos(a), s = Math.sin(a);
        return [p[0] * c - p[1] * s, p[0] * s + p[1] * c, p[2]];
    }

    function applyElementRotation(pt, rot) {
        if (!rot || !rot.angle) return pt;
        const o = rot.origin || [8, 8, 8];
        let p = [pt[0] - o[0], pt[1] - o[1], pt[2] - o[2]];
        const a = Number(rot.angle) * DEG;
        if (rot.axis === 'x') p = rotX(p, a);
        else if (rot.axis === 'y') p = rotY(p, a);
        else if (rot.axis === 'z') p = rotZ(p, a);
        if (rot.rescale) {
            const c = Math.abs(Math.cos(a));
            const s = c > 0.1 ? (1 / c) : 1;
            if (rot.axis === 'x') p = [p[0], p[1] * s, p[2] * s];
            else if (rot.axis === 'y') p = [p[0] * s, p[1], p[2] * s];
            else if (rot.axis === 'z') p = [p[0] * s, p[1] * s, p[2]];
        }
        return [p[0] + o[0], p[1] + o[1], p[2] + o[2]];
    }

    function uvQuad(uv, rotation) {
        const u1 = uv[0] / 16, v1 = uv[1] / 16, u2 = uv[2] / 16, v2 = uv[3] / 16;
        // [BL, BR, TR, TL] matching FACE_CORNERS order
        let coords = [[u1, v2], [u2, v2], [u2, v1], [u1, v1]];
        const steps = (((Math.round((Number(rotation) || 0) / 90)) % 4) + 4) % 4;
        for (let i = 0; i < steps; i++) {
            coords = [coords[1], coords[2], coords[3], coords[0]];
        }
        return coords;
    }

    function loadImage(src) {
        return new Promise((resolve) => {
            if (!src) return resolve(null);
            const img = new Image();
            img.onload = () => resolve(img);
            img.onerror = () => resolve(null);
            img.src = src;
        });
    }

    function compileShader(gl, type, src) {
        const sh = gl.createShader(type);
        gl.shaderSource(sh, src);
        gl.compileShader(sh);
        return sh;
    }

    function createProgram(gl) {
        const vs = compileShader(gl, gl.VERTEX_SHADER, VS_SRC);
        const fs = compileShader(gl, gl.FRAGMENT_SHADER, FS_SRC);
        const prog = gl.createProgram();
        gl.attachShader(prog, vs);
        gl.attachShader(prog, fs);
        gl.linkProgram(prog);
        gl.deleteShader(vs);
        gl.deleteShader(fs);
        return {
            prog,
            aPos: gl.getAttribLocation(prog, 'aPos'),
            aUv: gl.getAttribLocation(prog, 'aUv'),
            aShade: gl.getAttribLocation(prog, 'aShade'),
            uScale: gl.getUniformLocation(prog, 'uScale'),
            uAspectX: gl.getUniformLocation(prog, 'uAspectX'),
            uCenter: gl.getUniformLocation(prog, 'uCenter'),
            uUvFrame: gl.getUniformLocation(prog, 'uUvFrame'),
            uTex: gl.getUniformLocation(prog, 'uTex'),
        };
    }

    function createFallbackTex(gl) {
        const tex = gl.createTexture();
        gl.bindTexture(gl.TEXTURE_2D, tex);
        const px = new Uint8Array([
            248, 0, 248, 255, 0, 0, 0, 255,
            0, 0, 0, 255, 248, 0, 248, 255,
        ]);
        gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, 2, 2, 0, gl.RGBA, gl.UNSIGNED_BYTE, px);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
        return tex;
    }

    function uploadTexture(gl, img) {
        const tex = gl.createTexture();
        gl.bindTexture(gl.TEXTURE_2D, tex);
        gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, img);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
        gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
        return tex;
    }

    /**
     * Build per-texture vertex buffers in camera-transformed orthographic space.
     * Applies exact Minecraft Java ItemTransform (`T * Rx * Ry * Rz * S * (p - 8)`),
     * then optionally applies interactive mouse orbit (`extraOrbit = [pitch, yaw]`) on top!
     * Returns { batches: Map<texRef, Float32Array>, centerX, centerY, halfExtent }.
     */
    function buildGeometryBatches(payload, camRot, camScale, camTrans, extraOrbit) {
        const isFrontLight = payload.guiLight === 'front';
        const grouped = new Map();
        let minX = Infinity, maxX = -Infinity;
        let minY = Infinity, maxY = -Infinity;

        const rx = (camRot[0] || 0) * DEG;
        const ry = (camRot[1] || 0) * DEG;
        const rz = (camRot[2] || 0) * DEG;
        const sx = camScale[0] == null ? 1 : camScale[0];
        const sy = camScale[1] == null ? 1 : camScale[1];
        const sz = camScale[2] == null ? 1 : camScale[2];
        const tx = camTrans[0] || 0;
        const ty = camTrans[1] || 0;
        const tz = camTrans[2] || 0;
        const flipSign = (sx * sy * sz) < 0 ? -1 : 1;
        const orbPitch = extraOrbit ? (extraOrbit[0] || 0) * DEG : 0;
        const orbYaw = extraOrbit ? (extraOrbit[1] || 0) * DEG : 0;

        function transformPt(pt) {
            // Center around Minecraft model center (8, 8, 8)
            let p = [pt[0] - 8, pt[1] - 8, pt[2] - 8];
            p = [p[0] * sx, p[1] * sy, p[2] * sz];
            // Exact Minecraft Java `Quaternionf.rotationXYZ(rx, ry, rz)` = Rx * Ry * Rz
            p = rotZ(p, rz);
            p = rotY(p, ry);
            p = rotX(p, rx);
            p = [p[0] + tx, p[1] + ty, p[2] + tz];
            // Interactive turntable drag on top of the exact GUI icon pose
            if (orbYaw) p = rotY(p, orbYaw);
            if (orbPitch) p = rotX(p, orbPitch);
            if (p[0] < minX) minX = p[0];
            if (p[0] > maxX) maxX = p[0];
            if (p[1] < minY) minY = p[1];
            if (p[1] > maxY) maxY = p[1];
            return p;
        }

        function computeFaceShade(p0, p1, p2, elShade) {
            if (elShade === false) return 1.0;
            const e1x = p1[0] - p0[0], e1y = p1[1] - p0[1], e1z = p1[2] - p0[2];
            const e2x = p2[0] - p0[0], e2y = p2[1] - p0[1], e2z = p2[2] - p0[2];
            let nx = (e1y * e2z - e1z * e2y) * flipSign;
            let ny = (e1z * e2x - e1x * e2z) * flipSign;
            let nz = (e1x * e2y - e1y * e2x) * flipSign;
            const len = Math.hypot(nx, ny, nz);
            if (len < 1e-6) return 0.92;
            nx /= len; ny /= len; nz /= len;

            if (isFrontLight) {
                // Minecraft `gui_light: "front"` — bright front-lit weapon/tool icon look
                const d = Math.max(0, nx * 0.15 + ny * 0.35 + Math.abs(nz) * 0.92);
                return Math.min(1.0, 0.72 + 0.28 * d);
            }
            // Minecraft `gui_light: "side"` — classic 3D isometric block lighting
            const d1 = Math.max(0, nx * 0.20 + ny * 0.85 + nz * 0.49);
            const d2 = Math.max(0, -nx * 0.20 + ny * 0.15 + nz * 0.96);
            return Math.min(1.0, 0.52 + 0.38 * d1 + 0.16 * d2);
        }

        for (const el of (payload.elements || [])) {
            const x1 = Math.min(el.from[0], el.to[0]);
            const y1 = Math.min(el.from[1], el.to[1]);
            const z1 = Math.min(el.from[2], el.to[2]);
            const x2 = Math.max(el.from[0], el.to[0]);
            const y2 = Math.max(el.from[1], el.to[1]);
            const z2 = Math.max(el.from[2], el.to[2]);
            const rawCorners = [
                [x1, y1, z1], [x2, y1, z1], [x2, y2, z1], [x1, y2, z1],
                [x1, y1, z2], [x2, y1, z2], [x2, y2, z2], [x1, y2, z2],
            ].map(c => transformPt(applyElementRotation(c, el.rotation)));

            const faces = el.faces || {};
            for (const fname of Object.keys(faces)) {
                const cornerIdx = FACE_CORNERS[fname];
                if (!cornerIdx) continue;
                const f = faces[fname];
                const tex = f.texture || '';
                const uvs = uvQuad(f.uv || [0, 0, 16, 16], f.rotation || 0);
                let arr = grouped.get(tex);
                if (!arr) { arr = []; grouped.set(tex, arr); }

                const p0 = rawCorners[cornerIdx[0]], p1 = rawCorners[cornerIdx[1]];
                const p2 = rawCorners[cornerIdx[2]], p3 = rawCorners[cornerIdx[3]];
                const shade = computeFaceShade(p0, p1, p2, el.shade);
                // Triangle 1: 0, 1, 2; Triangle 2: 0, 2, 3
                arr.push(
                    p0[0], p0[1], p0[2], uvs[0][0], uvs[0][1], shade,
                    p1[0], p1[1], p1[2], uvs[1][0], uvs[1][1], shade,
                    p2[0], p2[1], p2[2], uvs[2][0], uvs[2][1], shade,
                    p0[0], p0[1], p0[2], uvs[0][0], uvs[0][1], shade,
                    p2[0], p2[1], p2[2], uvs[2][0], uvs[2][1], shade,
                    p3[0], p3[1], p3[2], uvs[3][0], uvs[3][1], shade,
                );
            }
        }

        const batches = new Map();
        for (const [tex, arr] of grouped.entries()) {
            batches.set(tex, new Float32Array(arr));
        }
        const hasBounds = Number.isFinite(minX) && Number.isFinite(maxX);
        const centerX = hasBounds ? (minX + maxX) * 0.5 : 0;
        const centerY = hasBounds ? (minY + maxY) * 0.5 : 0;
        const halfExtent = hasBounds
            ? Math.max((maxX - minX) * 0.5, (maxY - minY) * 0.5, 0.001)
            : 8.0;
        return { batches, centerX, centerY, halfExtent, flipSign };
    }

    function drawBatches(gl, pInfo, batches, texMap, fallbackTex, orthoScale, centerX, centerY, aspectX, uvFrameFn, cullMode) {
        gl.enable(gl.DEPTH_TEST);
        gl.depthFunc(gl.LEQUAL);
        gl.enable(gl.BLEND);
        gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
        if (cullMode === 'ccw' || cullMode === 'cw') {
            gl.enable(gl.CULL_FACE);
            gl.cullFace(gl.BACK);
            gl.frontFace(cullMode === 'cw' ? gl.CW : gl.CCW);
        } else {
            gl.disable(gl.CULL_FACE);
        }
        gl.clearColor(0, 0, 0, 0);
        gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);

        gl.useProgram(pInfo.prog);
        gl.uniform1f(pInfo.uScale, orthoScale);
        gl.uniform1f(pInfo.uAspectX, aspectX || 1.0);
        gl.uniform2f(pInfo.uCenter, centerX || 0, centerY || 0);
        gl.uniform1i(pInfo.uTex, 0);

        const buf = gl.createBuffer();
        gl.bindBuffer(gl.ARRAY_BUFFER, buf);
        const stride = 6 * 4;

        for (const [texRef, data] of batches.entries()) {
            if (!data.length) continue;
            const uvf = uvFrameFn ? uvFrameFn(texRef) : [1.0, 0.0];
            gl.uniform2f(pInfo.uUvFrame, uvf[0], uvf[1]);
            gl.activeTexture(gl.TEXTURE0);
            gl.bindTexture(gl.TEXTURE_2D, texMap.get(texRef) || fallbackTex);
            gl.bufferData(gl.ARRAY_BUFFER, data, gl.STATIC_DRAW);
            gl.enableVertexAttribArray(pInfo.aPos);
            gl.vertexAttribPointer(pInfo.aPos, 3, gl.FLOAT, false, stride, 0);
            gl.enableVertexAttribArray(pInfo.aUv);
            gl.vertexAttribPointer(pInfo.aUv, 2, gl.FLOAT, false, stride, 3 * 4);
            gl.enableVertexAttribArray(pInfo.aShade);
            gl.vertexAttribPointer(pInfo.aShade, 1, gl.FLOAT, false, stride, 5 * 4);
            gl.drawArrays(gl.TRIANGLES, 0, data.length / 6);
        }
        gl.deleteBuffer(buf);
    }

    /* ══════════════ Offscreen Batch Icon Renderer ══════════════ */

    const RENDER_DIM = 256;
    let offCanvas = null;
    let offGl = null;
    let offProg = null;
    let offFallback = null;

    function ensureOffscreen() {
        if (offGl) return true;
        offCanvas = document.createElement('canvas');
        offCanvas.width = RENDER_DIM;
        offCanvas.height = RENDER_DIM;
        offGl = offCanvas.getContext('webgl', {
            alpha: true,
            antialias: false,
            premultipliedAlpha: false,
            preserveDrawingBuffer: true,
        });
        if (!offGl) return false;
        offGl.viewport(0, 0, RENDER_DIM, RENDER_DIM);
        offProg = createProgram(offGl);
        offFallback = createFallbackTex(offGl);
        return true;
    }

    async function renderIconDataUrl(payload, outSize) {
        const size = Math.max(16, Math.min(256, Number(outSize) || 64));

        // Fast path for 2D flat items
        if (payload.is2d) {
            const src = payload.primaryTexture && payload.textures ? payload.textures[payload.primaryTexture] : null;
            if (!src) return null;
            const img = await loadImage(src);
            if (!img) return null;
            const c = document.createElement('canvas');
            c.width = size;
            c.height = size;
            const ctx = c.getContext('2d');
            ctx.imageSmoothingEnabled = false;
            ctx.drawImage(img, 0, 0, size, size);
            return c.toDataURL('image/png');
        }

        if (!ensureOffscreen()) return null;
        const gl = offGl;

        // Decode & upload only textures needed for this model, then dispose immediately
        const texMap = new Map();
        const entries = Object.entries(payload.textures || {});
        for (const [k, url] of entries) {
            const img = await loadImage(url);
            if (img) texMap.set(k, uploadTexture(gl, img));
        }

        const gui = payload.displayGui || { rotation: [30, 225, 0], translation: [0, 0, 0], scale: [0.625, 0.625, 0.625] };
        const { batches, centerX, centerY, halfExtent, flipSign } = buildGeometryBatches(
            payload,
            gui.rotation || [0, 0, 0],
            gui.scale || [1, 1, 1],
            gui.translation || [0, 0, 0],
            null
        );
        const orthoScale = 0.90 / Math.max(2.0, halfExtent);
        const anims = payload.textureAnims || {};
        drawBatches(gl, offProg, batches, texMap, offFallback, orthoScale, centerX, centerY, 1.0, (texRef) => {
            const a = anims[texRef];
            if (a && a.frameCount > 1) return [1.0 / a.frameCount, 0.0];
            return [1.0, 0.0];
        }, flipSign < 0 ? 'cw' : 'ccw');

        // Read back pixels and compute tight alpha crop
        const pixels = new Uint8Array(RENDER_DIM * RENDER_DIM * 4);
        gl.readPixels(0, 0, RENDER_DIM, RENDER_DIM, gl.RGBA, gl.UNSIGNED_BYTE, pixels);

        // Dispose GPU textures immediately (zero VRAM leaks across thousands of models)
        for (const t of texMap.values()) gl.deleteTexture(t);

        let minX = RENDER_DIM, minY = RENDER_DIM, maxX = -1, maxY = -1;
        for (let y = 0; y < RENDER_DIM; y++) {
            for (let x = 0; x < RENDER_DIM; x++) {
                const a = pixels[(y * RENDER_DIM + x) * 4 + 3];
                if (a > 8) {
                    const topY = RENDER_DIM - 1 - y;
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (topY < minY) minY = topY;
                    if (topY > maxY) maxY = topY;
                }
            }
        }

        if (maxX < minX || maxY < minY) return null;

        const bw = maxX - minX + 1;
        const bh = maxY - minY + 1;
        const side = Math.max(bw, bh);
        const pad = Math.max(2, Math.round(side * 0.06));
        const cropSide = side + pad * 2;
        const cx = minX + bw / 2;
        const cy = minY + bh / 2;
        const sx = cx - cropSide / 2;
        const sy = cy - cropSide / 2;

        const out = document.createElement('canvas');
        out.width = size;
        out.height = size;
        const ctx = out.getContext('2d');
        ctx.imageSmoothingEnabled = size < cropSide;
        ctx.imageSmoothingQuality = 'high';
        ctx.drawImage(offCanvas, sx, sy, cropSide, cropSide, 0, 0, size, size);
        return out.toDataURL('image/png');
    }

    /* ══════════════ Interactive 3D Orbit Preview ══════════════ */

    class OrbitPreview {
        constructor(canvas) {
            this.canvas = canvas;
            this.gl = canvas.getContext('webgl', { alpha: true, antialias: true, premultipliedAlpha: false });
            this.prog = this.gl ? createProgram(this.gl) : null;
            this.fallback = this.gl ? createFallbackTex(this.gl) : null;
            this.texMap = new Map();
            this.animTimelines = new Map();
            this.animPlaying = true;
            this._raf = null;
            this._animStart = 0;
            this._lastTick = -1;
            this.payload = null;
            this.yaw = 0;
            this.pitch = 0;
            this.zoom = 1.0;
            this._dragging = false;
            this._lastX = 0;
            this._lastY = 0;
            this._bindEvents();
        }

        hasAnimations() {
            return this.animTimelines.size > 0;
        }

        toggleAnim() {
            this.animPlaying = !this.animPlaying;
            if (this.animPlaying && this.animTimelines.size > 0) {
                this._startLoop();
            } else {
                this._stopLoop();
            }
            return this.animPlaying;
        }

        _stopLoop() {
            if (this._raf != null) {
                cancelAnimationFrame(this._raf);
                this._raf = null;
            }
        }

        _startLoop() {
            this._stopLoop();
            if (!this.animPlaying || this.animTimelines.size === 0) return;
            const step = (now) => {
                if (!this.animPlaying || !this.payload || this.animTimelines.size === 0) {
                    this._raf = null;
                    return;
                }
                const tick = Math.floor((now - this._animStart) / 50); // Minecraft 20 TPS (50ms/tick)
                if (tick !== this._lastTick) {
                    this._lastTick = tick;
                    this.draw();
                }
                this._raf = requestAnimationFrame(step);
            };
            this._raf = requestAnimationFrame(step);
        }

        _uvFrameForTex(texRef) {
            const tl = this.animTimelines.get(texRef);
            if (!tl || tl.frameCount <= 1 || tl.totalTicks <= 0) return [1.0, 0.0];
            const t = Math.max(0, this._lastTick) % tl.totalTicks;
            let frameIdx = 0;
            for (let i = 0; i < tl.frames.length; i++) {
                if (t < tl.frames[i].endTick) {
                    frameIdx = tl.frames[i].idx;
                    break;
                }
            }
            const vScale = 1.0 / tl.frameCount;
            return [vScale, frameIdx * vScale];
        }

        _bindEvents() {
            this.canvas.addEventListener('mousedown', (e) => {
                this._dragging = true;
                this._lastX = e.clientX;
                this._lastY = e.clientY;
            });
            window.addEventListener('mouseup', () => { this._dragging = false; });
            window.addEventListener('mousemove', (e) => {
                if (!this._dragging) return;
                this.yaw += (e.clientX - this._lastX) * 0.8;
                this.pitch = Math.max(-85, Math.min(85, this.pitch + (e.clientY - this._lastY) * 0.8));
                this._lastX = e.clientX;
                this._lastY = e.clientY;
                this.draw();
            });
            this.canvas.addEventListener('wheel', (e) => {
                e.preventDefault();
                this.zoom = Math.max(0.4, Math.min(2.6, this.zoom * (e.deltaY > 0 ? 0.9 : 1.1)));
                this.draw();
            }, { passive: false });
        }

        resetCamera() {
            this.yaw = 0;
            this.pitch = 0;
            this.zoom = 1.0;
            this.draw();
        }

        async setModel(payload) {
            if (!this.gl) return;
            this._stopLoop();
            for (const t of this.texMap.values()) this.gl.deleteTexture(t);
            this.texMap.clear();
            this.animTimelines.clear();
            this.payload = payload;
            if (!payload) {
                this.gl.clearColor(0, 0, 0, 0);
                this.gl.clear(this.gl.COLOR_BUFFER_BIT | this.gl.DEPTH_BUFFER_BIT);
                return;
            }
            for (const [k, url] of Object.entries(payload.textures || {})) {
                const img = await loadImage(url);
                if (img) this.texMap.set(k, uploadTexture(this.gl, img));
            }
            for (const [texRef, anim] of Object.entries(payload.textureAnims || {})) {
                if (!anim || anim.frameCount <= 1) continue;
                let totalTicks = 0;
                const frames = [];
                for (const pair of (anim.frameTicks || [])) {
                    const idx = Number(pair[0]) || 0;
                    const dur = Math.max(1, Number(pair[1]) || 1);
                    totalTicks += dur;
                    frames.push({ idx: idx % anim.frameCount, endTick: totalTicks });
                }
                if (totalTicks > 0) {
                    this.animTimelines.set(texRef, { frameCount: anim.frameCount, totalTicks, frames });
                }
            }
            // Start at exact GUI icon angle (0 drag offset) so Preview matches Icon 1:1
            this.yaw = 0;
            this.pitch = 0;
            this.zoom = 1.0;
            this._animStart = performance.now();
            this._lastTick = 0;
            this.draw();
            if (this.animTimelines.size > 0 && this.animPlaying) {
                this._startLoop();
            }
        }

        draw() {
            if (!this.gl || !this.payload) return;
            const gl = this.gl;
            gl.viewport(0, 0, this.canvas.width, this.canvas.height);
            const aspectX = this.canvas.height / Math.max(1, this.canvas.width);

            // For 2D items, draw a single crisp front quad (avoids mirrored north+south X overlap!)
            let p = this.payload;
            let gui = p.displayGui || { rotation: [30, 225, 0], translation: [0, 0, 0], scale: [0.625, 0.625, 0.625] };
            if (p.is2d && p.primaryTexture) {
                p = {
                    guiLight: 'front',
                    elements: [{
                        from: [0, 0, 8],
                        to: [16, 16, 8],
                        shade: false,
                        faces: {
                            south: { uv: [0, 0, 16, 16], texture: p.primaryTexture, rotation: 0 },
                        },
                    }],
                };
                gui = { rotation: [0, 0, 0], translation: [0, 0, 0], scale: [1, 1, 1] };
            }
            const { batches, centerX, centerY, halfExtent, flipSign } = buildGeometryBatches(
                p,
                gui.rotation || [0, 0, 0],
                gui.scale || [1, 1, 1],
                gui.translation || [0, 0, 0],
                [this.pitch, this.yaw]
            );
            const scale = (0.84 * this.zoom) / Math.max(2.0, halfExtent);
            drawBatches(gl, this.prog, batches, this.texMap, this.fallback, scale, centerX, centerY, aspectX, (t) => this._uvFrameForTex(t), this.payload.is2d ? null : (flipSign < 0 ? 'cw' : 'ccw'));
        }
    }

    window.J2BRenderer = {
        renderIconDataUrl,
        OrbitPreview,
    };
})();
