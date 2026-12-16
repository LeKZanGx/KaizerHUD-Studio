#!/usr/bin/env node
import fs from 'node:fs';
import path from 'node:path';
import readline from 'node:readline';
import { ProjectStorage, resolveProjectsDir, resolveCustomAssetsDir } from './storage.mjs';
import { generateArtPng, readPngSize } from './png_gen.mjs';
import {
  drawPixelArt,
  composeLayers,
  generateBarSet,
  generateAnimation,
  generateWidgetsHotbar,
  generateUiKit,
  importImageFile,
} from './art_engine.mjs';
import * as Pixel from './pixel_engine.mjs';
import {
  auditGuiMenu,
  compactGuiAudit,
  auditHudDesign,
} from './design_critic.mjs';
import { getLiveStatus, callLive } from './live_client.mjs';
import {
  HUD_TYPES,
  HUD_ANCHORS,
  resolveHudProjectsDir,
  newHudProjectData,
  newHudElement,
  inspectHudBudget,
  validateHudProject,
  applyLayoutOp,
  slugNs,
} from './hud_bridge.mjs';
import {
  TYPES,
  slug,
  newMenu,
  newProject,
  newElement,
  normalizeProject,
  addImage,
  pruneImages,
  validateProject,
  buildUiFlow,
  exportPluginYaml,
  groupOp,
  uid,
} from './studio_bridge.mjs';
import { studioPluginYaml, loadStudio } from './studio_export.mjs';
import {
  resolveDlgProjectsDir,
  newDlgProjectData,
  normalizeDlgProject,
  validateDlgProject,
  loadDlgExamples,
  normAnswer,
  applyPageFields,
  findDlgPage,
  fixRenamedRefs,
  DLG_THEMES,
} from './dlg_bridge.mjs';

import { briefQuestions, missingQuestions, elicitationSchema, chatQuestions, buildDesignSpec } from './design_brief.mjs';

const SERVER_INFO = { name: 'kaizer-studio-mcp', version: '2.2.0' };
const SUPPORTED_PROTOCOLS = ['2025-06-18', '2025-03-26', '2024-11-05'];

// What the connected client said it can do (initialize), e.g. { elicitation: {} }
const clientState = { capabilities: {}, protocolVersion: '2024-11-05', name: '' };
const canElicit = () => !!(clientState.capabilities && clientState.capabilities.elicitation);

// Requests this server sends to the client (elicitation/create) and are waiting for an answer
let serverReqSeq = 0;
const serverPending = new Map();
function sendServerRequest(method, params, timeoutMs = 10 * 60 * 1000) {
  const id = `kz-srv-${++serverReqSeq}`;
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      serverPending.delete(id);
      reject(new Error(`No answer to ${method} in ${Math.round(timeoutMs / 1000)} s`));
    }, timeoutMs);
    serverPending.set(id, {
      resolve: (v) => { clearTimeout(timer); resolve(v); },
      reject: (e) => { clearTimeout(timer); reject(e); },
    });
    process.stdout.write(JSON.stringify({ jsonrpc: '2.0', id, method, params }) + '\n');
  });
}

const guiStorage = new ProjectStorage(resolveProjectsDir());
const hudStorage = new ProjectStorage(resolveHudProjectsDir());
const dlgStorage = new ProjectStorage(resolveDlgProjectsDir());

// Tracks whether the AI visually inspected the workspace after its latest edit.
const previewGate = {
  gui: { lastMutatedAt: 0, lastPreviewAt: 0, mutationsSincePreview: 0 },
  hud: { lastMutatedAt: 0, lastPreviewAt: 0, mutationsSincePreview: 0 },
  dlg: { lastMutatedAt: 0, lastPreviewAt: 0, mutationsSincePreview: 0 },
};

function gateBucket(ws) {
  return previewGate[ws] || previewGate.gui;
}

function markMutated(ws) {
  const bucket = gateBucket(ws);
  bucket.lastMutatedAt = Date.now();
  bucket.mutationsSincePreview += 1;
}

function markPreviewed(ws) {
  const bucket = gateBucket(ws);
  bucket.lastPreviewAt = Date.now();
  bucket.mutationsSincePreview = 0;
}

function previewGateStatus(ws, isLive) {
  const bucket = gateBucket(ws);
  const needsVisualCheck = bucket.lastMutatedAt > bucket.lastPreviewAt;
  return {
    verified: !needsVisualCheck,
    mutationsSincePreview: bucket.mutationsSincePreview,
    ...(needsVisualCheck && isLive
      ? {
          warning: `Visual check skipped: ${bucket.mutationsSincePreview} edit(s) made since last studio_capture_preview. Call studio_capture_preview (try overlay: "hitboxes" or "safezones") to inspect visually before finishing.`,
        }
      : {}),
  };
}

const LAYOUT_OPS = [
  'align_left', 'align_center', 'align_right',
  'align_top', 'align_middle', 'align_bottom',
  'distribute_h', 'distribute_v',
  'stack_horizontal', 'stack_vertical',
  'mirror_h', 'mirror_v', 'snap_grid',
];

const TOOLS = [
  // ── 1. Studio Live & Vision (HUD + GUI) ──
  {
    name: 'studio_status',
    description: 'Check whether KaizerHUD Studio desktop app is open (Live Bridge), which workspace (hud or gui) is active, active project ID, active group/menu, and selected elements.',
    inputSchema: { type: 'object', properties: {}, additionalProperties: false },
  },
  {
    name: 'studio_switch_workspace',
    description: 'Switch the open KaizerHUD Studio window live between "hud" (Bedrock/Java HUD editor) and "gui" (GUI Studio cursor menus).',
    inputSchema: {
      type: 'object',
      properties: {
        workspace: { type: 'string', enum: ['hud', 'gui', 'dlg'] },
        force: { type: 'boolean', description: 'Switch even if current document has unsaved changes (default true)' },
      },
      required: ['workspace'],
    },
  },
  {
    name: 'studio_capture_preview',
    description: 'Capture a real-time PNG screenshot of the currently open HUD or GUI canvas so AI can visually inspect alignment, contrast, and spacing. Supports optional debug overlays (grid, hitboxes with red overlap highlights, safezones for hotbar/mobile/margins, or all).',
    inputSchema: {
      type: 'object',
      properties: {
        scale: { type: 'number', description: 'Render scale multiplier (1..3, default 2)' },
        overlay: {
          type: 'string',
          enum: ['none', 'grid', 'hitboxes', 'safezones', 'all'],
          description: 'Optional visual audit overlay drawn on top of the preview (default "none")',
        },
      },
      additionalProperties: false,
    },
  },
  {
    name: 'studio_layout_helper',
    description: `Align, distribute, stack, mirror, or snap multiple elements on either HUD or GUI (${LAYOUT_OPS.join(', ')}). Works live when the app is open, or on saved project_id.`,
    inputSchema: {
      type: 'object',
      properties: {
        workspace: { type: 'string', enum: ['hud', 'gui', 'dlg'] },
        op: { type: 'string', enum: LAYOUT_OPS },
        element_ids: { type: 'array', items: { type: ['string', 'number'] }, description: 'Element IDs to arrange (omitted = current live selection or all in active page/group)' },
        project_id: { type: 'string' },
        menu_id: { type: 'string', description: 'Required for offline GUI layout' },
        gap: { type: 'number', description: 'Pixel gap for distribute / stack ops' },
        grid: { type: 'number', description: 'Snap grid step in pixels (default 4)' },
      },
      required: ['op'],
    },
  },
  {
    name: 'studio_undo',
    description: 'Trigger Undo (Ctrl+Z) in the active live workspace (HUD or GUI).',
    inputSchema: { type: 'object', properties: {}, additionalProperties: false },
  },
  {
    name: 'studio_redo',
    description: 'Trigger Redo (Ctrl+Y) in the active live workspace (HUD or GUI).',
    inputSchema: { type: 'object', properties: {}, additionalProperties: false },
  },
  {
    name: 'studio_save',
    description: 'Save the currently active HUD or GUI project in the running desktop window.',
    inputSchema: {
      type: 'object',
      properties: {
        name: { type: 'string', description: 'Project name (needed only if project has never been saved yet)' },
      },
    },
  },

  // ── 2. Creative Art Engine (design from scratch in any style) ──
  {
    name: 'art_render_svg',
    description: 'Render arbitrary AI-authored SVG markup (paths, gradients, glows, filters, HUD ornaments, icons) into a crisp RGBA PNG via Live WebView Canvas. Optionally attach directly to a HUD element, HUD widgets, or GUI image.',
    inputSchema: {
      type: 'object',
      properties: {
        svg: { type: 'string', description: 'Complete <svg xmlns="http://www.w3.org/2000/svg" ...>...</svg> markup' },
        width: { type: 'number', description: 'Logical width in pixels' },
        height: { type: 'number', description: 'Logical height in pixels' },
        scale: { type: 'number', description: 'Detail scale 1, 2, or 4 (default 2 for GUI, 1 for HUD)' },
        crisp: { type: 'boolean', description: 'Disable smoothing for pixel-crisp SVG' },
        attach_to: {
          type: 'object',
          description: 'Optional target: { target: "hud_new"|"hud_element"|"hud_widgets"|"gui_image"|"gui_new_image"|"gui_button", element_id?, menu_id?, project_id?, name?, offset?, anchor_from?, group?, hover? }',
        },
      },
      required: ['svg', 'width', 'height'],
    },
  },
  {
    name: 'art_draw_pixel_art',
    description: 'Draw crisp pixel-art RGBA PNG from a color palette and ASCII character grid (with mirror_x/y, auto_outline, and integer scale). Works both live and offline; can attach directly to HUD or GUI.',
    inputSchema: {
      type: 'object',
      properties: {
        palette: { type: 'object', description: 'Char -> hex color (#RRGGBB or #RRGGBBAA) or null for transparent' },
        grid: { type: 'array', items: { type: 'string' }, description: 'Array of equal-width strings representing pixel rows' },
        scale: { type: 'number', description: 'Integer pixel scale 1..16 (default 1)' },
        mirror_x: { type: 'boolean' },
        mirror_y: { type: 'boolean' },
        outline_color: { type: 'string', description: 'Optional 1px auto-outline hex color' },
        attach_to: { type: 'object', description: 'Optional target to insert/attach onto HUD or GUI immediately' },
      },
      required: ['palette', 'grid'],
    },
  },
  {
    name: 'art_compose_layers',
    description: 'Compose custom procedural RGBA artwork from layered primitives (rect, rounded_rect, chamfer_rect, linear_gradient, radial_glow, circle, ring, line, polygon, border[solid|double|bevel|ornate_corners|cyber_brackets], scanlines, texture_noise[stone|wood|parchment|metal], gems, rivets, drop_shadow, pixel_art). Works live and offline.',
    inputSchema: {
      type: 'object',
      properties: {
        width: { type: 'number' },
        height: { type: 'number' },
        background: { type: 'string' },
        layers: { type: 'array', items: { type: 'object' } },
        attach_to: { type: 'object', description: 'Optional target to insert/attach onto HUD or GUI immediately' },
      },
      required: ['width', 'height', 'layers'],
    },
  },
  {
    name: 'art_generate_bar_set',
    description: 'Generate a custom 17-frame (0..16) HUD status bar set (horizontal/vertical, chamfer/rounded/square, slanted, segmented, glow highlight + optional poison/wither/absorption/freeze/hunger variants). Can create or update a HUD bar element directly.',
    inputSchema: {
      type: 'object',
      properties: {
        width: { type: 'number', description: 'Bar width in px (default 96)' },
        height: { type: 'number', description: 'Bar height in px (default 12)' },
        steps: { type: 'number', description: 'Steps (default 16 for Bedrock HUD)' },
        direction: { type: 'string', enum: ['horizontal', 'vertical'] },
        fill_color: { type: 'string' },
        fill_color_end: { type: 'string' },
        empty_color: { type: 'string' },
        border_color: { type: 'string' },
        highlight_color: { type: 'string' },
        corner_style: { type: 'string', enum: ['chamfer', 'rounded', 'square'] },
        segments: { type: 'number', description: 'Optional segment count (e.g. 10 for segmented RPG bar)' },
        slant: { type: 'number', description: 'Horizontal skew -0.6..0.6 for sci-fi/cyberpunk slanted bars' },
        padding: { type: 'number' },
        status_variants: { type: 'array', items: { type: 'string', enum: ['poison', 'wither', 'absorption', 'freeze', 'hunger'] } },
        attach_to: { type: 'object', description: 'Optional { target: "hud_new_bar"|"hud_element", barType?, name?, offset?, anchor_from?, group?, element_id?, project_id? }' },
      },
    },
  },
  {
    name: 'art_generate_animation',
    description: 'Generate multi-frame animated flipbook PNG frames (pulse_glow, shimmer_sweep, spin_gem, flicker_flame, scan_radar, or custom per-frame specs) for animated HUD images or GUI buttons/images.',
    inputSchema: {
      type: 'object',
      properties: {
        width: { type: 'number' },
        height: { type: 'number' },
        frame_count: { type: 'number' },
        fps: { type: 'number' },
        effect: { type: 'string', enum: ['pulse_glow', 'shimmer_sweep', 'spin_gem', 'flicker_flame', 'scan_radar'] },
        base_layers: { type: 'array', items: { type: 'object' } },
        frames: { type: 'array', description: 'Optional explicit per-frame layer arrays or pixel_art objects' },
        accent_color: { type: 'string' },
        attach_to: { type: 'object', description: 'Optional { target: "hud_new_anim"|"hud_element"|"gui_new_image", element_id?, menu_id?, project_id?, name?, offset?, anchor_from?, group? }' },
      },
    },
  },
  {
    name: 'art_generate_widgets',
    description: 'Generate a custom 256x256 Bedrock widgets.png (9-slot hotbar + selected slot highlight) in any custom color/style. Can apply directly to the active or specified HUD project.',
    inputSchema: {
      type: 'object',
      properties: {
        style: { type: 'string', enum: ['rpg', 'cyberpunk', 'pixel', 'minimal'] },
        bg_color: { type: 'string' },
        slot_color: { type: 'string' },
        border_color: { type: 'string' },
        accent_color: { type: 'string' },
        select_color: { type: 'string' },
        corner_style: { type: 'string', enum: ['chamfer', 'square'] },
        apply_to_hud: { type: 'boolean', description: 'If true, set widgetsImageData on the active HUD (or project_id)' },
        project_id: { type: 'string' },
      },
    },
  },
  {
    name: 'art_generate_ui_kit',
    description: 'Generate a cohesive multi-piece GUI texture kit (panel, header, card, button_normal, button_hover, button_accent_normal, button_accent_hover, divider) plus matching Design Tokens in ONE call so every page in a project shares one consistent professional art direction. Set attach_to_project: true to register all 8 images directly in the GUI project (live or offline) and get their image_ids immediately.',
    inputSchema: {
      type: 'object',
      properties: {
        theme: {
          type: 'string',
          enum: ['bedrock_ore', 'dark_fantasy', 'cyberpunk', 'anime_glass', 'cozy_pixel', 'esports_minimal', 'parchment_rpg'],
          description: 'Curated art-direction preset (default "dark_fantasy"). bedrock_ore = the new Bedrock UI look (flat, 1 px dark outline, green primary). Take it from gui_design_brief when the user has not picked one.',
        },
        name_prefix: { type: 'string', description: 'Optional filename prefix for attached images (default = theme)' },
        bg_color: { type: 'string', description: 'Optional panel background hex override' },
        surface_color: { type: 'string', description: 'Optional card/button surface hex override' },
        border_color: { type: 'string', description: 'Optional border hex override' },
        accent_color: { type: 'string', description: 'Optional primary accent hex override' },
        panel_width: { type: 'number', description: 'Logical panel width (default 320)' },
        panel_height: { type: 'number', description: 'Logical panel height (default 200)' },
        card_width: { type: 'number', description: 'Logical card width (default 88)' },
        card_height: { type: 'number', description: 'Logical card height (default 76)' },
        button_width: { type: 'number', description: 'Logical button width (default 96)' },
        button_height: { type: 'number', description: 'Logical button height (default 24)' },
        detail: { type: 'number', enum: [1, 2, 4], description: 'Texture crispness multiplier (default 2)' },
        attach_to_project: { type: 'boolean', description: 'If true, add all 8 textures into the active (or project_id) GUI project and return image_ids' },
        project_id: { type: 'string', description: 'GUI project_id when offline (or targeting a specific saved project)' },
      },
    },
  },
  {
    name: 'gui_design_brief',
    description: 'Ask the user what they want BEFORE designing a GUI menu or HUD: purpose, style (bedrock_ore, dark_fantasy, cyberpunk, anime_glass, cozy_pixel, esports_minimal, parchment_rpg), mood, main colour, layout density, size, Java/Bedrock, animation, notes. Call it first whenever the user did not already say both the purpose and the style. If the client supports MCP elicitation, the user gets a form and the result is status "ready" with a spec. Otherwise the result is status "needs_answers" with questions: ask the user ALL of them in ONE chat message, wait for the reply, then call again with answers. The "ready" spec holds art_generate_ui_kit arguments, layout plan, typography, motion and next steps.',
    inputSchema: {
      type: 'object',
      properties: {
        workspace: { type: 'string', enum: ['gui', 'hud'], description: 'gui (menu page, default) or hud' },
        request: { type: 'string', description: "The user's own words about what they want (shown in the form, used for nothing else)" },
        answers: {
          type: 'object',
          description: 'Answers already known (from the request or the user\'s chat reply): { purpose, style, mood, accent, density, size, platform, motion, notes }. Free text is fine ("cyber punk", "#ff4499", "big").',
        },
        ask: { type: 'string', enum: ['auto', 'form', 'chat', 'none'], description: 'auto (default): form if the client supports it, else chat questions. chat: always return questions. none: skip asking and fill defaults.' },
        ask_all: { type: 'boolean', description: 'Ask the optional questions too (default true). false = only purpose and style.' },
      },
    },
  },
  {
    name: 'art_import_file',
    description: 'Import a local PNG/WebP/JPG image file from disk and attach it to a HUD element, HUD widgets.png, or GUI project image.',
    inputSchema: {
      type: 'object',
      properties: {
        file_path: { type: 'string' },
        attach_to: { type: 'object' },
      },
      required: ['file_path'],
    },
  },

  // ── 2b. Pixel Studio for AI (pixel_*): layered pixel art, the same picture model as the app's Pixel Studio ──
  {
    name: 'pixel_canvas',
    description: 'Pixel Studio for AI: make and manage pixel-art canvases (layers x frames, the same picture model as the app\'s Pixel Studio, up to 512x512, 16 layers, 32 frames). Works with the app closed. action "create": a blank w x h, a starter ("bar_fill", "bar_track", "heart", "gem", "icon_frame", "crosshair", "panel", "button", "slot"; colour from starter_color), or an existing picture to touch up: from { data_url | file_path (PNG) | hud_element_id | gui_image_id | gui_element_id + menu_id | dlg_texture (dialogueBg, portraitFrame, avatar, nameplate, answerBg) , project_id }. Pictures drawn in Pixel Studio before come back with their layers. "list", "get" (zoomed preview image + layers, frames, colours), "duplicate", "delete", "rename", "resize" (w, h, anchor), "scale" (factor 2 or 0.5). Then draw with pixel_draw, check with pixel_review, put it in with pixel_place.',
    inputSchema: {
      type: 'object',
      properties: {
        action: { type: 'string', enum: ['create', 'list', 'get', 'duplicate', 'delete', 'rename', 'resize', 'scale'] },
        canvas_id: { type: 'string', description: 'For every action except create and list' },
        name: { type: 'string', description: 'Picture name (becomes the texture / image name)' },
        w: { type: 'number', description: 'Width in pixels 1..512 (create / resize)' },
        h: { type: 'number', description: 'Height in pixels 1..512 (create / resize)' },
        fps: { type: 'number', description: 'Animation speed 1..30 (default 8)' },
        background: { type: 'string', description: 'create: optional solid background layer (#RRGGBB[AA])' },
        starter: { type: 'string', enum: ['bar_fill', 'bar_track', 'heart', 'gem', 'icon_frame', 'crosshair', 'panel', 'button', 'slot'] },
        starter_color: { type: 'string', description: 'Main colour of the starter (#RRGGBB)' },
        from: { type: 'object', description: '{ data_url } | { file_path } | { hud_element_id, project_id? } | { gui_image_id, project_id? } | { gui_element_id, menu_id, project_id? } | { dlg_texture, project_id? }' },
        anchor: { type: 'string', enum: ['top_left', 'top', 'top_right', 'left', 'center', 'right', 'bottom_left', 'bottom', 'bottom_right'], description: 'resize: where the old picture stays (default top_left)' },
        factor: { type: 'number', enum: [2, 0.5], description: 'scale: nearest-neighbour x2 or x0.5' },
        preview: { type: 'boolean', description: 'Return a zoomed preview image (default true for create/get)' },
      },
      required: ['action'],
    },
  },
  {
    name: 'pixel_draw',
    description: `Draw on a pixel canvas with a list of operations, in order (one call can draw a whole sprite). Returns a zoomed preview image so you can see the result.
Every op may set: layer (index from the bottom, or name; default top layer), frame (default 0), color, color2 (#RRGGBB[AA]), size (brush 1..8), round (round brush), mirror_x / mirror_y (symmetry), pattern: "dither" (checkerboard of color and color2). A layer with lock: true keeps its see-through pixels (paint only on what is drawn). An active selection limits drawing.
Ops:
- pixels {points:[[x,y]...]} · pencil {points: path, pixel_perfect (default true for size 1: no doubled corners)} · line {from:[x,y], to:[x,y], clean: true = equal pixel steps 1:1/1:2/1:3}
- rect {x,y,w,h, filled, radius} · ellipse {x,y,w,h | cx,cy,r, filled} · fill {x,y, contiguous (default true)}
- gradient {from, to, color -> color2, mode: steps|dither|smooth, steps 2..12, only_drawn} · text {x,y,text, scale 1..4, bold, outline (in color2)} (built-in 3x5 pixel font)
- grid {x,y, rows:["..ab.."], palette:{a:"#hex", ".": null}, scale} (ASCII stamp) · paste {canvas_id, x, y} (another canvas)
- erase {points | x,y,w,h | nothing = whole layer} · shade {points | x,y,w,h, amount -0.5..0.5}
- outline {color | selective: true = darker shade of each edge colour, corners} · bevel {light, dark} (light from top left) · shadow {dx, dy, color}
- replace {from, to} · adjust {hue, saturation, brightness, contrast} · symmetric {axis: x (left->right) | y}
- flip {axis x|y} (selection, or whole picture) · rotate {dir: cw|ccw} · offset {dx, dy} (wraps: check tile seams)
- select {mode: rect (x,y,w,h) | color (x,y) | drawn | all | none | invert, add}
Pixel-art tips: few colours per object (a ramp from pixel_palette), 1 px dark or selective outline for small HUD icons, light from the top left, no half see-through edge pixels.`,
    inputSchema: {
      type: 'object',
      properties: {
        canvas_id: { type: 'string' },
        ops: { type: 'array', items: { type: 'object' }, description: 'Operations, applied in order' },
        layer: { description: 'Default layer for ops without one (index or name)' },
        frame: { type: 'number', description: 'Default frame for ops without one' },
        preview: { type: 'boolean', description: 'Return a preview image (default true)' },
        preview_size: { type: 'number', description: 'Preview size in px, 32..512 (default 256)' },
      },
      required: ['canvas_id', 'ops'],
    },
  },
  {
    name: 'pixel_layers',
    description: 'Layers and animation frames of a pixel canvas. Layer actions: add (name, above), duplicate, delete, rename (name), visible (value), opacity (value 0..100), lock (value: paint only on drawn pixels), move (to), merge_down, flatten. Frame actions: frame_add (empty, after frame), frame_copy (copy of frame), frame_delete, frame_move (to), fps (value 1..30). A picture with 2+ frames becomes an animation in HUD / GUI.',
    inputSchema: {
      type: 'object',
      properties: {
        canvas_id: { type: 'string' },
        action: { type: 'string', enum: ['add', 'duplicate', 'delete', 'rename', 'visible', 'opacity', 'lock', 'move', 'merge_down', 'flatten', 'frame_add', 'frame_copy', 'frame_delete', 'frame_move', 'fps'] },
        layer: { description: 'Layer index (0 = bottom) or name' },
        above: { description: 'add: put the new layer above this one' },
        frame: { type: 'number' },
        name: { type: 'string' },
        value: { description: 'visible / lock: boolean; opacity: 0..100; fps: 1..30' },
        to: { type: 'number', description: 'move / frame_move: new index' },
      },
      required: ['canvas_id', 'action'],
    },
  },
  {
    name: 'pixel_palette',
    description: 'Colours for pixel art. action "ramp": a hue-shifted ramp from one base colour (shadows lean to blue, highlights to yellow, like a pixel artist would shade). "presets": the Pixel Studio palettes (studio, greys, warm, cool). "analyze": the colours a canvas uses with counts. "starters": the ready pictures pixel_canvas can start from.',
    inputSchema: {
      type: 'object',
      properties: {
        action: { type: 'string', enum: ['ramp', 'presets', 'analyze', 'starters'] },
        base: { type: 'string', description: 'ramp: base colour #RRGGBB' },
        count: { type: 'number', description: 'ramp: 3..9 shades (default 7)' },
        hue_shift: { type: 'boolean', description: 'ramp: shift hue in shadows and highlights (default true)' },
        canvas_id: { type: 'string', description: 'analyze' },
      },
      required: ['action'],
    },
  },
  {
    name: 'pixel_review',
    description: 'Check a pixel canvas against pixel-art principles before placing it: colour count for its size, near-duplicate shades (noise), half see-through pixels (dirty edges in Minecraft), lone pixels, doubled corners in 1 px lines (jaggies), missing outline on small icons, odd x even icon size. Returns a score, findings with fixes, and a preview image.',
    inputSchema: {
      type: 'object',
      properties: {
        canvas_id: { type: 'string' },
        purpose: { type: 'string', enum: ['icon', 'bar', 'panel', 'sprite'], description: 'What it is for (default icon)' },
      },
      required: ['canvas_id'],
    },
  },
  {
    name: 'pixel_place',
    description: 'Put pixel canvases into a project, live in the open app or offline on disk. Layers are kept, so the user can open the picture in Pixel Studio (double-click / Edit Pixels) and keep drawing. Targets: hud_image (new Image; 2+ frames = animation), hud_bar (new Status Bar, cut into 16 fill steps), hud_element (replace the picture of element_id: image or bar), gui_image (new picture element on menu_id; frames = animation; without menu_id only the image is added and its image_id returned), gui_element (replace the picture of element_id on menu_id), dlg_texture (slot: dialogueBg | portraitFrame | avatar | nameplate | answerBg). Several canvas_ids are placed one after another (staggered).',
    inputSchema: {
      type: 'object',
      properties: {
        canvas_id: { type: 'string' },
        canvas_ids: { type: 'array', items: { type: 'string' } },
        target: { type: 'string', enum: ['hud_image', 'hud_bar', 'hud_element', 'gui_image', 'gui_element', 'dlg_texture'] },
        project_id: { type: 'string', description: 'Needed when the app is closed or shows another workspace' },
        name: { type: 'string' },
        element_id: { description: 'hud_element / gui_element' },
        menu_id: { type: 'string', description: 'gui_image / gui_element' },
        slot: { type: 'string', enum: ['dialogueBg', 'portraitFrame', 'avatar', 'nameplate', 'answerBg'] },
        offset: { type: 'array', items: { type: 'number' }, description: 'HUD [x, y] from the anchor' },
        anchor_from: { type: 'string', description: 'HUD anchor (default top_left)' },
        group: { type: 'string', description: 'HUD group' },
        layer: { type: 'number', description: 'HUD draw layer (default 100 image, 101 bar)' },
        size: { type: 'array', items: { type: 'number' }, description: 'HUD size on screen [w, h] (default the picture size)' },
        x: { type: 'number' },
        y: { type: 'number' },
        bar_direction: { type: 'string', enum: ['left', 'right', 'center', 'top', 'bottom'], description: 'hud_bar: which way it fills (default left)' },
        bar_type: { type: 'string', enum: ['hp', 'food', 'armor', 'air', 'custom'], description: 'hud_bar (default hp)' },
        bar_papi: { type: 'string', description: 'custom bar: value placeholder, e.g. %mmocore_mana%' },
        bar_max: { type: 'string', description: 'custom bar: max placeholder or number' },
      },
      required: ['target'],
    },
  },
  {
    name: 'pixel_studio',
    description: 'The app\'s own Pixel Studio window (needs KaizerHUD Studio open). action "open": show canvases there as tabs so the user can keep drawing with every tool; the user\'s Save adds them to the open HUD / GUI (or the dialogue slots named by the canvases). action "read": copy the pictures open in the user\'s Pixel Studio into pixel canvases, to look at or continue what the user drew.',
    inputSchema: {
      type: 'object',
      properties: {
        action: { type: 'string', enum: ['open', 'read'] },
        canvas_ids: { type: 'array', items: { type: 'string' } },
        title: { type: 'string' },
      },
      required: ['action'],
    },
  },

  // ── 3. HUD Studio Tools (Live when open + Offline fallback) ──
  {
    name: 'hud_list_projects',
    description: 'List all saved HUD Studio projects in the local projects/ folder (plus active project ID if live).',
    inputSchema: { type: 'object', properties: {}, additionalProperties: false },
  },
  {
    name: 'hud_get_project',
    description: 'Read a HUD Studio project (from live window if matching/active, or from disk by project_id). Binary imageData omitted unless include_images=true.',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string', description: 'Optional when live HUD window is open' },
        include_images: { type: 'boolean' },
      },
    },
  },
  {
    name: 'hud_create_project',
    description: 'Create a new empty HUD Studio project (and open it live if KaizerHUD Studio is open).',
    inputSchema: {
      type: 'object',
      properties: {
        name: { type: 'string' },
        namespace: { type: 'string' },
        nameplate_position: { type: 'string', enum: ['top_left', 'top_right', 'top_middle'] },
        nameplate_mobile_offset: { type: 'number' },
        open_live: { type: 'boolean', description: 'Default true when live' },
      },
      required: ['name'],
    },
  },
  {
    name: 'hud_open_project',
    description: 'Load a saved HUD Studio project into the running desktop app window for live editing.',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
      },
      required: ['project_id'],
    },
  },
  {
    name: 'hud_delete_project',
    description: 'Delete a HUD Studio project JSON file by project_id.',
    inputSchema: {
      type: 'object',
      properties: { project_id: { type: 'string' } },
      required: ['project_id'],
    },
  },
  {
    name: 'hud_manage_group',
    description: 'List, add, select, rename, or delete HUD layer groups in the active (or specified) HUD project.',
    inputSchema: {
      type: 'object',
      properties: {
        action: { type: 'string', enum: ['list', 'add', 'select', 'rename', 'delete'] },
        group: { type: 'string' },
        new_name: { type: 'string' },
        project_id: { type: 'string' },
      },
      required: ['action'],
    },
  },
  {
    name: 'hud_add_element',
    description: `Add a HUD element (${HUD_TYPES.join(', ')}) with full anchor/offset/size/PAPI/bar/visibility properties. Updates canvas immediately when live.`,
    inputSchema: {
      type: 'object',
      properties: {
        type: { type: 'string', enum: HUD_TYPES },
        project_id: { type: 'string', description: 'Optional when HUD Studio is open live' },
        name: { type: 'string' },
        group: { type: 'string' },
        anchor_from: { type: 'string', enum: HUD_ANCHORS },
        anchor_to: { type: 'string', enum: HUD_ANCHORS },
        offset: { type: 'array', items: { type: 'number' }, description: '[x, y] relative to anchor' },
        size: { type: 'array', items: { type: 'number' }, description: '[width, height] in GUI px' },
        layer: { type: 'number' },
        alpha: { type: 'number' },
        props: { type: 'object', description: 'Extra fields (papi_placeholder, pad_auto, pad_length, font_size, color, shadow, text_anchor_from, barType, barCustomPapi, barCustomMax, visibilityEnabled, visibilityPapi, visibilityOperator, visibilityValue, etc.)' },
      },
      required: ['type'],
    },
  },
  {
    name: 'hud_update_element',
    description: 'Update any fields on an existing HUD element by element_id (updates live on screen if open).',
    inputSchema: {
      type: 'object',
      properties: {
        element_id: { type: 'number' },
        patch: { type: 'object' },
        project_id: { type: 'string' },
      },
      required: ['element_id', 'patch'],
    },
  },
  {
    name: 'hud_delete_element',
    description: 'Remove a HUD element by element_id.',
    inputSchema: {
      type: 'object',
      properties: {
        element_id: { type: 'number' },
        project_id: { type: 'string' },
      },
      required: ['element_id'],
    },
  },
  {
    name: 'hud_batch_elements',
    description: 'Add/update multiple HUD elements in one atomic step (great for building complete panels, bars, and text rows cleanly in 1 Undo checkpoint).',
    inputSchema: {
      type: 'object',
      properties: {
        operations: {
          type: 'array',
          items: { type: 'object' },
          description: 'Array of { op: "add"|"update"|"delete", ...fields }',
        },
        project_id: { type: 'string' },
      },
      required: ['operations'],
    },
  },
  {
    name: 'hud_inspect_budget',
    description: 'Inspect HUD Studio Multi-Bank byte usage (25B prefix + bars + text slots across up to 8 Title banks).',
    inputSchema: {
      type: 'object',
      properties: { project_id: { type: 'string' } },
    },
  },
  {
    name: 'hud_validate',
    description: 'Validate HUD project namespace, elements, anchors, PAPI slots, and Multi-Bank limits.',
    inputSchema: {
      type: 'object',
      properties: { project_id: { type: 'string' } },
    },
  },
  {
    name: 'hud_preview_code',
    description: 'Generate actual Bedrock ui/hud_screen.json and the KaizerCore HUD file (plugins/KaizerCore/hud/hud.yml) via Rust codegen engine (requires running app bridge).',
    inputSchema: {
      type: 'object',
      properties: { project_id: { type: 'string' } },
    },
  },
  {
    name: 'hud_export_pack',
    description: 'Export the HUD project to an output.zip path or sync directly into a Bedrock development_resource_packs folder (requires running app bridge).',
    inputSchema: {
      type: 'object',
      properties: {
        mode: { type: 'string', enum: ['zip', 'sync_folder'] },
        path: { type: 'string', description: 'Output .zip path or sync folder path' },
        force: { type: 'boolean' },
        project_id: { type: 'string' },
      },
      required: ['mode', 'path'],
    },
  },

  // ── 4. GUI Studio Tools (Original 17 upgraded to Live + 4 new live tools) ──
  {
    name: 'list_projects',
    description: 'List all GUI Studio projects stored in the local gui_projects directory.',
    inputSchema: { type: 'object', properties: {}, additionalProperties: false },
  },
  {
    name: 'get_project',
    description: 'Read a GUI Studio project by ID (or active live project if omitted). Base64 image data omitted unless include_images=true.',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
        include_images: { type: 'boolean' },
      },
    },
  },
  {
    name: 'create_project',
    description: 'Create a new GUI Studio project (and open it live if GUI Studio is active).',
    inputSchema: {
      type: 'object',
      properties: {
        name: { type: 'string' },
        namespace: { type: 'string' },
        pack_host: { type: 'string', enum: ['itemsadder', 'nexo', 'oraxen', 'zip'] },
      },
      required: ['name'],
    },
  },
  {
    name: 'delete_project',
    description: 'Delete a GUI Studio project JSON file by ID.',
    inputSchema: {
      type: 'object',
      properties: { project_id: { type: 'string' } },
      required: ['project_id'],
    },
  },
  {
    name: 'gui_open_project',
    description: 'Open an existing GUI Studio project in the running desktop window (switches to GUI workspace if needed).',
    inputSchema: {
      type: 'object',
      properties: { project_id: { type: 'string' } },
      required: ['project_id'],
    },
  },
  {
    name: 'gui_open_menu',
    description: 'Switch the live GUI Studio canvas to view a specific menu page.',
    inputSchema: {
      type: 'object',
      properties: { menu_id: { type: 'string' } },
      required: ['menu_id'],
    },
  },
  {
    name: 'list_menus',
    description: 'List all menus inside a GUI project with dimensions, commands, pagination links, and element counts.',
    inputSchema: {
      type: 'object',
      properties: { project_id: { type: 'string' } },
    },
  },
  {
    name: 'get_menu',
    description: 'Get a single menu object and all of its elements.',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
        menu_id: { type: 'string' },
      },
      required: ['menu_id'],
    },
  },
  {
    name: 'upsert_menu',
    description: 'Create or update a menu in a GUI project (live in GUI Studio if active, or offline).',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
        menu_id: { type: 'string' },
        title: { type: 'string' },
        command: { type: 'string' },
        width: { type: 'number' },
        height: { type: 'number' },
        fullscreen: { type: 'boolean' },
        javaMode: { type: 'string', enum: ['hologram', 'mouse'], description: 'Java display mode: hologram (default) or mouse (Minecraft Dialog window, 1.21.6+)' },
        mouseClose: { type: 'string', description: 'Close button text on Real mouse pages (default "Close")' },
        mouseTitle: { type: 'boolean', description: 'Show the page title bar on Real mouse pages (default false)' },
        backdrop: { type: 'string' },
        backdrop_alpha: { type: 'number' },
        refresh_ticks: { type: 'number' },
        open_sound: { type: 'string' },
        prev_page: { type: 'string' },
        next_page: { type: 'string' },
      },
      required: ['menu_id'],
    },
  },
  {
    name: 'delete_menu',
    description: 'Delete a menu from a GUI project and prune unused images.',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
        menu_id: { type: 'string' },
      },
      required: ['menu_id'],
    },
  },
  {
    name: 'add_element',
    description: `Add an element (${TYPES.join(', ')}) to a GUI menu (updates live canvas immediately when open).`,
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
        menu_id: { type: 'string' },
        type: { type: 'string', enum: TYPES },
        id: { type: 'string' },
        name: { type: 'string' },
        x: { type: 'number' },
        y: { type: 'number' },
        w: { type: 'number' },
        h: { type: 'number' },
        props: { type: 'object' },
      },
      required: ['menu_id', 'type'],
    },
  },
  {
    name: 'gui_batch_elements',
    description: 'Add/update/delete multiple elements in one GUI menu atomically (live in 1 Undo checkpoint when GUI Studio is open).',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
        menu_id: { type: 'string' },
        operations: { type: 'array', items: { type: 'object' } },
      },
      required: ['menu_id', 'operations'],
    },
  },
  {
    name: 'update_element',
    description: 'Patch fields on an existing GUI element.',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
        menu_id: { type: 'string' },
        element_id: { type: 'string' },
        patch: { type: 'object' },
      },
      required: ['menu_id', 'element_id', 'patch'],
    },
  },
  {
    name: 'delete_element',
    description: 'Remove an element from a GUI menu and prune unused images.',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
        menu_id: { type: 'string' },
        element_id: { type: 'string' },
      },
      required: ['menu_id', 'element_id'],
    },
  },
  {
    name: 'gui_set_animation',
    description: 'Set Opening / Cascade motion on a GUI menu OR entrance / loop / hover / press motion on a GUI element.',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
        menu_id: { type: 'string' },
        target: { type: 'string', enum: ['menu', 'element'] },
        element_id: { type: 'string' },
        motion: { type: 'object', description: 'For menu: { open, openMs, cascade, cascadeMs, cascadeGap }. For element: { intro, introDelay, introMs, loop, loopAmount, loopMs, hover, press }' },
      },
      required: ['menu_id', 'target', 'motion'],
    },
  },
  {
    name: 'link_menus',
    description: 'Connect two GUI menus via nextPage/prevPage or via a button action open:<target_menu>.',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
        from_menu: { type: 'string' },
        to_menu: { type: 'string' },
        mode: { type: 'string', enum: ['button', 'next_page', 'prev_page'] },
        button_id: { type: 'string' },
        create_button: { type: 'boolean' },
        button_label: { type: 'string' },
        x: { type: 'number' },
        y: { type: 'number' },
        w: { type: 'number' },
        h: { type: 'number' },
      },
      required: ['from_menu', 'to_menu', 'mode'],
    },
  },
  {
    name: 'gui_group',
    description: 'Group elements of a GUI menu (like Ctrl+G in GUI Studio) so ONE set of PAPI visibility conditions applies to all of them, instead of adding the same condition to every element. On export each member gets the group conditions in front of its own (all must pass). action: create (element_ids, optional name + visibility) | update (group_id or name; name, visibility replaces the list, add_element_ids, remove_element_ids) | ungroup (group_id; keep_conditions default true copies the group conditions onto each member) | list.',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
        menu_id: { type: 'string' },
        action: { type: 'string', enum: ['create', 'update', 'ungroup', 'list'] },
        group_id: { type: 'string', description: 'Group id (or its name) for update / ungroup' },
        name: { type: 'string' },
        element_ids: { type: 'array', items: { type: 'string' }, description: 'create: the members' },
        add_element_ids: { type: 'array', items: { type: 'string' } },
        remove_element_ids: { type: 'array', items: { type: 'string' } },
        visibility: {
          type: 'array',
          description: 'AND conditions: [{ papi: "%vault_rank%", op: "==", value: "VIP", invert: false }]. op: == != >= <= > < contains !contains empty !empty perm (perm: papi is the permission node)',
          items: { type: 'object', properties: { papi: { type: 'string' }, op: { type: 'string' }, value: { type: 'string' }, invert: { type: 'boolean' } }, required: ['papi'] },
        },
        keep_conditions: { type: 'boolean' },
        repeat: {
          type: 'object',
          description: 'update: draw the group several times (lists / grids). {i} in any text, placeholder, item, action or condition of the members becomes the copy number (start, start+1, …); {i0} counts from 0. E.g. a top-10: count 10, dy 22, text "%ajlb_lb_kills_{i}_alltime_name%".',
          properties: { count: { type: 'number' }, cols: { type: 'number' }, dx: { type: 'number' }, dy: { type: 'number' }, start: { type: 'number' } },
        },
      },
      required: ['menu_id', 'action'],
    },
  },
  {
    name: 'gui_review_menu',
    description: 'Design review of a GUI menu page, like a player would meet it: text that may not fit its box, buttons that do nothing or overlap, click targets too small, elements off the page, pages nothing opens, pages with no Back / Close. Run it after building or changing a page, fix what it lists, then look with studio_capture_preview (when GUI Studio is open). Omit menu_id to review every page.',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
        menu_id: { type: 'string' },
      },
    },
  },
  {
    name: 'gui_live',
    description: 'KaizerLive Sync between the open GUI Studio and a Minecraft server running KaizerCore (GUI Studio must be open and linked with /kcore link). action: status (server, online players, testers, drafts) | push_draft (send the menus as a draft: only players with kaizerui.live see it) | open_in_game (open the current page for an online player) | pull (merge menus edited on the server into the project) | publish (every player gets it, files are written on the server, ItemsAdder / CraftEngine reload runs). Publish changes the live server: ask the user first and pass confirm: true only when they said yes.',
    inputSchema: {
      type: 'object',
      properties: {
        action: { type: 'string', enum: ['status', 'push_draft', 'open_in_game', 'pull', 'publish'] },
        player: { type: 'string', description: 'open_in_game: the player name' },
        confirm: { type: 'boolean', description: 'publish: true only after the user agreed' },
      },
      required: ['action'],
    },
  },
  {
    name: 'get_ui_flow',
    description: 'Inspect navigation graph (nodes, edges, brokenLinks, orphanPages) across all menus in a GUI project.',
    inputSchema: {
      type: 'object',
      properties: { project_id: { type: 'string' } },
    },
  },
  {
    name: 'generate_panel_image',
    description: 'Generate a quick panel/button/slot/stage PNG (rpg/flat/pixel) and register it in GUI project.images. For full bespoke graphics use art_render_svg, art_compose_layers, or art_draw_pixel_art.',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
        name: { type: 'string' },
        kind: { type: 'string', enum: ['panel', 'button', 'slot', 'stage'] },
        style: { type: 'string', enum: ['rpg', 'flat', 'pixel'] },
        w: { type: 'number' },
        h: { type: 'number' },
        detail: { type: 'number', enum: [1, 2, 4] },
        primary_color: { type: 'string' },
        accent_color: { type: 'string' },
        bg_top: { type: 'string' },
        bg_bot: { type: 'string' },
        hover: { type: 'boolean' },
      },
    },
  },
  {
    name: 'add_image_from_file',
    description: 'Import an existing local PNG file into GUI project.images.',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
        file_path: { type: 'string' },
        name: { type: 'string' },
        detail: { type: 'number', enum: [1, 2, 4, 8] },
      },
      required: ['file_path'],
    },
  },
  {
    name: 'validate_project',
    description: 'Validate GUI project schema, broken links, missing images, and navigation orphans.',
    inputSchema: {
      type: 'object',
      properties: { project_id: { type: 'string' } },
    },
  },
  {
    name: 'export_plugin_yaml',
    description: 'Generate KaizerCore plugin YAML files (studio.yml and menus/*.yml of one GUI set). Optionally write them to out_dir — use plugins/KaizerCore/gui/<namespace>/ (KaizerCore 1.0.9+: every GUI set has its own folder).',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string' },
        out_dir: { type: 'string' },
      },
    },
  },
  {
    name: 'assets_list_custom',
    description: 'List imported plugin custom items and 3D models (ItemsAdder, Nexo, Oraxen, ModelEngine 4, BetterModel) cached in Studio.',
    inputSchema: {
      type: 'object',
      properties: {
        provider: { type: 'string', enum: ['itemsadder', 'nexo', 'oraxen', 'modelengine', 'bettermodel', 'resourcepack'] },
        kind: { type: 'string', enum: ['item', 'custom_model'] },
        query: { type: 'string' },
        limit: { type: 'number' },
      },
    },
  },

  // ── 5. Dialogue Studio Tools (Live when open + Offline fallback) ──
  {
    name: 'dlg_list_projects',
    description: 'List all saved Dialogue Studio projects in the dlg_projects/ folder (plus active project ID when live).',
    inputSchema: { type: 'object', properties: {}, additionalProperties: false },
  },
  {
    name: 'dlg_get_project',
    description: 'Read a Dialogue Studio project (from the live window when active, or from disk by project_id). Returns the full dialogue: pages, choices, theme, colors, sounds, settings.',
    inputSchema: {
      type: 'object',
      properties: { project_id: { type: 'string', description: 'Optional when the live Dialogue Studio window is open' } },
    },
  },
  {
    name: 'dlg_create_project',
    description: 'Create a new Dialogue Studio project — empty, or pre-filled from one of the bundled examples (see dlg_list_examples). Opens live in Dialogue Studio when it is active.',
    inputSchema: {
      type: 'object',
      properties: {
        name: { type: 'string', description: 'Dialogue id (used in game: /kcore dlg start <id>)' },
        example_index: { type: 'number', description: 'Pre-fill from a bundled example (0-based, see dlg_list_examples)' },
        open_live: { type: 'boolean', description: 'Default true when live' },
      },
    },
  },
  {
    name: 'dlg_delete_project',
    description: 'Delete a Dialogue Studio project JSON file by project_id.',
    inputSchema: {
      type: 'object',
      properties: { project_id: { type: 'string' } },
      required: ['project_id'],
    },
  },
  {
    name: 'dlg_open_project',
    description: 'Load a saved Dialogue Studio project into the running desktop window for live editing (switches to the dlg workspace if needed).',
    inputSchema: {
      type: 'object',
      properties: { project_id: { type: 'string' } },
      required: ['project_id'],
    },
  },
  {
    name: 'dlg_list_examples',
    description: 'List the bundled ready-made example dialogues (royal quest, shopkeeper, story chain, sci-fi terminal, warlock, fisher) with their page counts and feature notes.',
    inputSchema: { type: 'object', properties: {}, additionalProperties: false },
  },
  {
    name: 'dlg_apply_example',
    description: 'Replace the current dialogue with one of the bundled examples as a NEW project (the previous project is preserved). Great starting point for a custom NPC dialogue.',
    inputSchema: {
      type: 'object',
      properties: {
        index: { type: 'number' },
        name: { type: 'string', description: 'Example name instead of index (exact match)' },
      },
    },
  },
  {
    name: 'dlg_set_style',
    description: 'Set dialogue-wide style: theme (royal_kingdom, warm_parchment, emerald_grove, cyber_neon, void_arcane, frost_citadel), colors, sounds, settings (typing speed, freeze, prevent exit/skip), speaker name, namespace, or dialogue id.',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string', description: 'Optional when Dialogue Studio is open live' },
        theme: { type: 'string', enum: ['royal_kingdom', 'warm_parchment', 'emerald_grove', 'cyber_neon', 'void_arcane', 'frost_citadel'] },
        colors: { type: 'object', description: '{ name, dialogue, answer, selected } hex colors like #ffea9f' },
        settings: { type: 'object', description: '{ typingSpeed, range, effect: freeze|none, answerNumbers, preventExit, preventSkip, showName, showPortrait, backgroundFog, bedrockMode: hybrid|hud|form }' },
        sounds: { type: 'object', description: '{ typing, selection, confirm } as "sound.key;volume;pitch"' },
        speaker: { type: 'string' },
        namespace: { type: 'string' },
        dialogue_id: { type: 'string' },
      },
    },
  },
  {
    name: 'dlg_manage_page',
    description: 'Add, update, delete, rename or reorder a dialogue page. Lines support hex colors (&#RRGGBB) and legacy &0-&f codes; actions support console:/player:/message:/sound:/menu: prefixes; long text auto-splits into parts in game.',
    inputSchema: {
      type: 'object',
      properties: {
        action: { type: 'string', enum: ['add', 'update', 'delete', 'rename', 'reorder'] },
        project_id: { type: 'string', description: 'Optional when Dialogue Studio is open live' },
        page_id: { type: 'string' },
        new_id: { type: 'string', description: 'rename: the new page id (all links are re-pointed automatically)' },
        index: { type: 'number', description: 'add/reorder: position in the page list (0-based)' },
        page: {
          type: 'object',
          description: 'add/update fields: { id, speaker, lines: string[], goto, preActions: string[], postActions: string[], exitActions: string[], answers: [{ id, text, goto, condition, reply: string[], sound, actions: string[] }] }',
        },
      },
      required: ['action'],
    },
  },
  {
    name: 'dlg_manage_answer',
    description: 'Add, update or delete a player choice on a dialogue page. Choices support goto (target page), condition (perm:node or PAPI expression like %player_level% >= 10), reply (NPC answer without leaving the page), sound and actions.',
    inputSchema: {
      type: 'object',
      properties: {
        action: { type: 'string', enum: ['add', 'update', 'delete'] },
        project_id: { type: 'string', description: 'Optional when Dialogue Studio is open live' },
        page_id: { type: 'string' },
        answer_id: { type: 'string' },
        answer_index: { type: 'number', description: '0-based position alternative to answer_id' },
        answer: {
          type: 'object',
          description: '{ id, text, goto, condition, reply: string[], sound, actions: string[] }',
        },
      },
      required: ['action', 'page_id'],
    },
  },
  {
    name: 'dlg_link_pages',
    description: 'Link two dialogue pages: mode "goto" chains pages automatically (no choices), mode "choice" points one of the page\'s choices at the target page (creates the choice when missing).',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string', description: 'Optional when Dialogue Studio is open live' },
        from: { type: 'string' },
        to: { type: 'string' },
        mode: { type: 'string', enum: ['goto', 'choice'] },
        choice_index: { type: 'number', description: 'choice mode: 0-based choice position (creates a new choice when omitted)' },
        choice_label: { type: 'string' },
      },
      required: ['from', 'to'],
    },
  },
  {
    name: 'dlg_validate',
    description: 'Validate a dialogue project: missing dialogue/page ids, duplicate page ids, broken links, unreachable pages, empty text — same checks as the Studio export dialog.',
    inputSchema: {
      type: 'object',
      properties: { project_id: { type: 'string', description: 'Optional when Dialogue Studio is open live' } },
    },
  },
  {
    name: 'dlg_export',
    description: 'Export the dialogue bundle zip (KaizerCore dialogues/<id>.yml + Bedrock .mcpack + Java resource pack) to an output path. Requires the running desktop app (Rust codegen); the dialogue does NOT need to be open in the editor — pass project_id to export any saved project.',
    inputSchema: {
      type: 'object',
      properties: {
        project_id: { type: 'string', description: 'Optional when Dialogue Studio is open live' },
        output_path: { type: 'string', description: 'Where to write the .zip (e.g. C:/server/KaizerDialogue_bundle.zip)' },
        pack_host: { type: 'string', enum: ['craftengine', 'itemsadder', 'nexo', 'oraxen', 'zip'] },
        geyser_platform: { type: 'string', enum: ['spigot', 'velocity', 'bungeecord', 'fabric', 'standalone'] },
      },
      required: ['output_path'],
    },
  },
];

const SERVER_INSTRUCTIONS = `KaizerHUD Studio MCP v2.1: build professional Minecraft menus (GUI Studio: Java 3D hologram + Bedrock form from one design) and HUDs.

Standard Workflow (GUI Menu):
0. Ask first: unless the user already told you BOTH what the page is for AND the style, call gui_design_brief before designing anything (also for HUDs: workspace "hud"). It shows the user a form when the client supports it; if it returns status "needs_answers", ask the user its questions in ONE chat message, wait for the reply, and call it again with answers. Then follow the returned spec (theme, accent, sizes, layout plan, motion). Skip this only for small edits to an existing page, or when the user says to just build it (then use ask "none").
1. studio_status first. When Studio is open, every edit shows live on canvas (with Undo).
2. Establish ONE cohesive art direction before placing elements: call art_generate_ui_kit (with the arguments from the design brief spec) (attach_to_project: true) for a matching panel/header/card/normal+hover button kit + color tokens, or author custom SVGs with art_render_svg. Never ship plain untextured fallback button boxes.
3. Build pages with upsert_menu + gui_batch_elements. Every batch response includes an automatic inline designAudit (score 0..100 + topIssues) — iterate until score >= 85 and zero errors.
4. Call gui_review_menu, fix all issues, then ALWAYS call studio_capture_preview (try overlay: "hitboxes" or "safezones" on first pass, then overlay: "none" for final look) before finishing.
5. Call validate_project before export_plugin_yaml (checks both Java YAML and Bedrock server_form.json).

Pro Design Non-Negotiables (apply to every menu & HUD):
- Contrast: text & button labels must meet >= 4.5:1 WCAG contrast on dark/translucent panels (use #f8fafc / #ffe082 + shadow: true; avoid dark gray on dark slate).
- Visual Hierarchy: titles scale 1.5-2.0, section headers 1.1-1.3, body/prices 0.9-1.0. Never make every text layer the same size.
- Grid & Spacing: snap to an 8px grid, keep 10-14px outer breathing margin inside panels, equal gaps across sibling cards/buttons (use studio_layout_helper), and hitboxes >= 28x18px (ideal 36x22px+ for primary buttons).
- Tactile Polish: assign both normal + hoverImage (or hoverScale: 1.05 + hoverSound) on interactive buttons, and add a subtle menu entrance motion (gui_set_animation).
- Architecture: shared PAPI visibility -> one group (gui_group); lists/grids -> one grouped row + repeat {count, cols, dx, dy} with {i}; daily limits -> cooldown:24h@key / limit:3/day@key + {cooldown:key}; every page needs a clear exit (close / back / open:<menu>).
- HUD Safe Zones (480x270): keep x=140..340, y=220..270 clear for vanilla hotbar/EXP (unless replacing widgets.png), keep top-center y=0..24 clear for Bedrock mobile touch buttons, and layer cleanly (panel 100 -> icons/bars 101 -> text 102+).
- KaizerLive Sync (gui_live): push_draft is safe (testers only). publish changes the live server — ask the user and pass confirm: true only after they agree.

Pixel art (pixel_* tools, same picture model as the app's Pixel Studio, works offline):
- pixel_canvas create (blank, a starter, or from an existing HUD/GUI/Dialogue picture) -> pixel_draw (many ops per call; look at the returned preview) -> pixel_review (fix until score >= 85) -> pixel_place (hud_image / hud_bar / gui_image / dlg_texture ...).
- Draw like a pixel artist: plan the silhouette first, then a small ramp per material (pixel_palette ramp), light from the top left, 1 px dark or selective outline on small HUD icons, clean lines (pencil is pixel-perfect, line clean: true), dither only for texture or gradients, no half see-through edge pixels. Use layers (outline / colour / shading) and mirror_x for symmetric sprites.
- Several related pictures (HP, mana and stamina bars; a set of icons) = several canvases placed together with canvas_ids.
- When the user wants to draw too: pixel_studio open puts your canvases in the app's Pixel Studio; pixel_studio read brings the user's drawing back.`;

const PROMPTS = [
  {
    name: 'build_menu',
    description: 'Build a complete, cohesive GUI menu page (shop, warps, kits, main hub, leaderboard…) with matching art kit, polish, and visual review',
    arguments: [
      { name: 'kind', description: 'What the page is for, e.g. "shop with 8 items", "warps", "daily rewards", "top 10 kills"', required: true },
      { name: 'style', description: 'Look and feel, e.g. "bedrock_ore", "dark_fantasy", "cyberpunk", "anime_glass", "cozy_pixel", "esports_minimal", "parchment_rpg" (empty = ask me)', required: false },
    ],
  },
  {
    name: 'review_menu',
    description: 'Audit a GUI menu page for design quality, contrast, spacing, and bugs, then fix and visually verify',
    arguments: [{ name: 'menu_id', description: 'The page id (empty = the open page)', required: false }],
  },
  {
    name: 'redesign_polish',
    description: 'Upgrade an existing GUI menu to AAA / pro polish: generate matching UI kit, hover states, typography hierarchy, grid alignment, motion, and verify visually',
    arguments: [
      { name: 'menu_id', description: 'The page id to polish (empty = the open page)', required: false },
      { name: 'theme', description: 'Target theme: bedrock_ore, dark_fantasy, cyberpunk, anime_glass, cozy_pixel, esports_minimal, parchment_rpg (empty = ask me)', required: false },
    ],
  },
  {
    name: 'build_hud_theme',
    description: 'Design a complete bespoke Minecraft HUD (480x270) with matching panel, custom 16-step status bars, widgets hotbar, safe-zone check, and visual inspection',
    arguments: [
      { name: 'theme', description: 'Visual theme, e.g. "cyberpunk holo", "dark gothic rpg", "cozy pixel", "bedrock ore" (empty = ask me)', required: false },
    ],
  },
  {
    name: 'draw_pixel_art',
    description: 'Draw pixel art (icons, bars, frames, sprites, animations) with the pixel_* tools the way a pixel artist would, review it and put it into the HUD, a GUI menu or a dialogue',
    arguments: [
      { name: 'what', description: 'What to draw, e.g. "a set of 3 bars: health, mana, stamina", "a 16x16 coin icon that spins", "dialogue portrait frame"', required: true },
      { name: 'where', description: 'hud, gui or dlg (empty = the open workspace)', required: false },
      { name: 'style', description: 'Look, e.g. "bright cartoon", "dark fantasy", "match my HUD" (empty = ask me)', required: false },
    ],
  },
  {
    name: 'vip_section',
    description: 'Make part of a menu visible only to players who meet a condition (rank, level, permission)',
    arguments: [{ name: 'condition', description: 'e.g. "%vault_rank% is VIP", "level 20+", "permission kaizer.vip"', required: true }],
  },
];

function promptMessages(name, args) {
  const a = args || {};
  if (name === 'build_menu') {
    return `Build a pro-quality GUI Studio menu page: ${a.kind || 'a main hub'}${a.style ? `, style: ${a.style}` : ''}.
Steps:
0. Call gui_design_brief with answers { purpose: ${JSON.stringify(a.kind || '')}${a.style ? `, style: ${JSON.stringify(a.style)}` : ''} } and request set to my words. If it returns "needs_answers", ask me its questions in ONE message and wait for my reply, then call it again with my answers. Use the returned spec for everything below.
1. studio_status -> read kaizer://docs/design_system.
2. Call art_generate_ui_kit with the spec's art_generate_ui_kit arguments (attach_to_project: true) — or art_render_svg for bespoke ornaments — so panels, cards, and normal+hover buttons share ONE cohesive visual language and token palette.
3. Create/update the page (upsert_menu) and build the layout (gui_batch_elements) using an 8px grid, clear title/body typography hierarchy, real actions (open:, back, close, buy:/sell:, console:, cooldown:/limit:), and group + repeat with {i} for any repeated list or grid. Add subtle menu motion with gui_set_animation.
4. Check the inline designAudit and run gui_review_menu -> fix every issue until designAudit.score >= 88.
5. Call studio_capture_preview (first with overlay: "hitboxes" to verify zero collisions/margins, then overlay: "none" to inspect final contrast & aesthetics). Summarize what you built and the final design score.`;
  }
  if (name === 'review_menu') {
    return `Review the GUI menu page ${a.menu_id ? `"${a.menu_id}"` : 'that is open'}:
1. Run gui_review_menu${a.menu_id ? ` with menu_id "${a.menu_id}"` : ''} to inspect both technical hints and quantitative designAudit (WCAG contrast, hitbox sizes/overlaps, spacing/alignment, typography hierarchy, hover polish).
2. Call studio_capture_preview with overlay: "hitboxes" to inspect real layout geometry visually.
3. Fix every error, warning, and high-impact polish issue (align rows with studio_layout_helper, improve contrast, add missing hover states or Back/Close navigation).
4. Re-capture studio_capture_preview (overlay: "none") to verify the improvement, then report before/after design score and changes.`;
  }
  if (name === 'redesign_polish') {
    return `Elevate the GUI menu ${a.menu_id ? `"${a.menu_id}"` : '(currently open)'} to pro game-UI polish${a.theme ? ` in "${a.theme}" theme` : ''}:
${a.theme ? '' : '0. No theme given: call gui_design_brief (ask_all: false is fine, purpose = what the page is for) and ask me its questions before changing the look.\n'}1. studio_status -> inspect the current menu (get_menu) and run gui_review_menu + studio_capture_preview (overlay: "hitboxes") to see its baseline.
2. Generate a cohesive texture kit via art_generate_ui_kit (attach_to_project: true) and/or custom icons via art_render_svg.
3. Upgrade every button with matching image + hoverImage + hoverScale/hoverSound, establish clear Title (1.6x) / Subtitle (1.0x) / Accent typography hierarchy using the kit tokens, align all grids cleanly via studio_layout_helper, and add entrance motion via gui_set_animation.
4. Verify with gui_review_menu (target score >= 90) and studio_capture_preview (overlay: "none"), then report the before/after score.`;
  }
  if (name === 'draw_pixel_art') {
    return `Draw pixel art: ${a.what || 'a HUD icon'}${a.where ? ` for ${a.where}` : ''}${a.style ? `, style: ${a.style}` : ''}.
${a.style ? '' : '0. No style given: ask me in ONE short message (look, main colours, size) before drawing.\n'}1. studio_status (which workspace is open). For a touch-up of an existing picture, pixel_canvas create with from (hud_element_id / gui_element_id / dlg_texture).
2. Pick sizes that suit the place (HUD icons 9-16 px, bars about 80x8, GUI icons 16-32 px) and one ramp per material with pixel_palette ramp.
3. pixel_canvas create (one canvas per picture; a starter when it fits), then pixel_draw in passes on layers: silhouette, flat colours, shading (light from the top left), highlights, outline (selective for icons). Use mirror_x for symmetric shapes, pencil / clean lines, and frames (pixel_layers frame_copy) for animation.
4. Look at every returned preview, run pixel_review and fix until score >= 85.
5. pixel_place them (canvas_ids for a set), then studio_capture_preview to see them in place. Tell me I can double-click a HUD picture (or use Edit pixels in GUI / Draw… in Dialogue) to keep drawing in Pixel Studio.`;
  }
  if (name === 'build_hud_theme') {
    return `Design a bespoke Minecraft HUD (480x270)${a.theme ? ` in "${a.theme}" style` : ''}:
${a.theme ? '' : '0. No theme given: call gui_design_brief with workspace "hud", ask me its questions in ONE message, wait for my reply, then follow the spec.\n'}1. studio_status -> read kaizer://docs/design_system.
2. Craft matching HUD graphics: custom backing panel (art_render_svg or art_compose_layers), custom 16-step HP/Food/Mana bars (art_generate_bar_set), and matching hotbar (art_generate_widgets).
3. Assemble HUD elements with clean layering (panel=100, head/bars=101, shadowed text=102+), keeping hotbar (x=140..340, y=220..270) and mobile top-center (y=0..24) clear.
4. Run hud_inspect_budget and hud_validate (target designAudit.score >= 90), then studio_capture_preview with overlay: "safezones" followed by overlay: "none" to visually verify.`;
  }
  if (name === 'vip_section') {
    return `On the open GUI menu, make the part I point at (ask me which elements if it is not clear) visible only when: ${a.condition || 'the player is VIP'}.
Put those elements in one group with gui_group (action create, with the visibility condition on the group — not on each element). Use PlaceholderAPI placeholders (e.g. %vault_rank%, %player_level%) or op "perm" for a permission node. Then check it with gui_review_menu.`;
  }
  throw new Error(`Unknown prompt: ${name}`);
}

const SCHEMA_DOC = `# KaizerHUD Studio Unified MCP v2.0 Schema

## Live vs Offline Mode
- When KaizerHUD Studio is open, Live Bridge runs automatically on 127.0.0.1 (check via \`studio_status\`).
- Every HUD or GUI edit pushes straight to the open canvas in real time with highlight feedback and Undo history (\`studio_undo\`).
- Call \`studio_capture_preview\` after laying out a screen to visually inspect the rendered PNG and fix overlaps or alignment.

## HUD Studio (${HUD_TYPES.join(', ')})
- Bedrock virtual canvas: \`480 x 270\` units.
- Anchors: \`${HUD_ANCHORS.join(', ')}\`.
- \`barType\`: \`hp\`, \`food\`, \`armor\`, \`air\`, \`exp\`, \`custom\` (\`barCustomPapi\`, \`barCustomMax\`, \`barCustomTag\`).
- Custom bar slices: \`slicedImages\` takes 16 frames (\`[1..16]\` from \`art_generate_bar_set\`).
- Text slots use \`papi_placeholder\` + \`pad_auto\` (auto-calculated Multi-Bank Title budget up to 8 banks / ~2,000B via KaizerCore).

## GUI Studio (${TYPES.join(', ')})
- \`button.actions\` / \`input.actions\`:
  - Navigation & Vars: \`open:<menu_id>?k1=v1&k2=v2\`, \`back\`, \`next\`, \`prev\`, \`close\`, \`set:<var>=<val>\`, \`add:<var>=<delta>\`, \`mul:<var>=<factor>\`, \`input:<var>\`, \`spin:<roulette_id>\`, \`scroll:<area_id>:<dx>:<dy>\`.
  - Built-in Vault Economy (Optional): \`buy:<item_id>:<qty>:<total_price>\`, \`sell:<item_id>:<qty>:<total_price>\`, \`sellhand:<unit_price>\`, \`pay:<amount>\`, \`trade:<mode>:<item_id>:<qty>:<total_price>\`.
  - External Plugins / Commands: \`player:<cmd>\`, \`console:<cmd>\`, \`message:<text>\`, \`sound:<key>\`, \`server:<proxy>\`, \`event:<key>\`.
- Dynamic Session Variables & Inline Math: set params via \`open:confirm?item_id=ia:ns:sword&item_name=Fire Sword&unit_price=500\` or let players edit values with an \`input\` element (\`varName: "qty"\`). Use \`{qty}\`, \`{item_id}\`, and arithmetic like \`{qty*unit_price}\` in Text, Button labels, Item IDs, and Console/Player commands!
- \`item.item\`: \`minecraft:diamond_sword\`, \`itemsadder:ns:id\` / \`ia:ns:id\`, \`nexo:id\`, \`oraxen:id\`, \`custom:<mat>:<cmd>\`, \`model:<mat>:<ns>:<key>\`, \`slot:head|chest|legs|feet|hand|offhand\`, or \`{item_id}\`.
- \`custom_model\`: \`{ modelId: "meg:dragon" | "bm:boss", animation: "idle", scale3d: 1, angle: 20, spin: false, spinSpeed: 45, hitboxW: 1, hitboxH: 2 }\`.
- \`input\`: \`{ varName: "qty", inputType: "number"|"slider"|"text", defaultValue: "1", min: 1, max: 64, step: 1, prefix: "Qty: ", suffix: "", promptTitle, placeholder, textColor, bgColor, borderColor, scale, shadow, align, actions }\`.
- \`roulette\`: Crate roulette (\`{ slotSize, slotGap, durationSec, spinStyle: "csgo"|"tease"|"slot_v"|"flash"|"flip", reels, cardCount, tickSound, winSound, pointerColor, bgColor, rewards: [{ id, name, color, item, weight, actions }] }\`; \`reels\`: 1..5 columns for \`slot_v\`; \`cardCount\`: 3..9 cards for \`flash\`/\`flip\`). Trigger via \`spin:<roulette_id>\` on a button.
- \`scroll_area\`: In-page scrollable/pannable viewport (\`{ scrollMode: "vertical"|"horizontal"|"pan2d"|"both", contentW, contentH, stepPx, showScrollbar, bgColor, borderColor }\`). Attach children by setting child element \`scrollGroup\` to the \`scroll_area\` element's \`id\`, or trigger \`scroll:<area_id>:<dx>:<dy>\`.
- \`player_model\`: \`{ java3d, outfit, pose, turn, angle, spinSpeed }\`.

## Storage Locations
- HUD projects: \`${resolveHudProjectsDir()}\` (env \`KAIZER_HUD_PROJECTS_DIR\`)
- GUI projects: \`${resolveProjectsDir()}\` (env \`KAIZER_GUI_PROJECTS_DIR\`)
- Dialogue projects: \`${resolveDlgProjectsDir()}\` (env \`KAIZER_DLG_PROJECTS_DIR\`) — dlg_* tools edit offline files or live through the bridge; dlg_export needs the app open
- Custom plugin assets cache: \`${resolveCustomAssetsDir()}\` (env \`KAIZER_CUSTOM_ASSETS_DIR\`)
`;

const DESIGN_SYSTEM_DOC = `# KaizerHUD Studio Pro Game UI Playbook (HUD + GUI)

Craft bespoke, cohesive game interfaces — never ship plain untextured boxes or flat typography.
Start every multi-page GUI project with \`art_generate_ui_kit\` (\`attach_to_project: true\`) for one unified texture & token kit, then enrich focal elements with \`art_render_svg\`, \`art_compose_layers\`, \`art_draw_pixel_art\`, \`art_generate_bar_set\`, \`art_generate_animation\`, and \`art_generate_widgets\`.

## 1. GUI Studio Architecture (Java 3D Hologram + Bedrock Form)
- **Standard Canvas Sizes:** Main menu \`320 x 200\` (or \`360 x 220\` for rich shops/dashboards); compact modal/confirm dialog \`220 x 130\`. Keep sibling pages consistent (1-2 sizes per project).
- **8px Spatial Grid & Breathing Room:**
  - Outer panel frame: \`(0, 0, W, H)\` at bottom layer.
  - Safe inner margin: **10-14px** from outer border so content never hugs the frame.
  - Header bar: height \`26-32px\` across top inner width; place page Title on left/center and Close (\`✕\`) or Back button cleanly in top-right/bottom-left.
  - Card grids: 3-column grid on \`320px\` canvas -> inner width \`296px\`, \`gap: 8px\`, each card \`93px\` wide; 4-column grid -> \`68px\` wide. Use \`studio_layout_helper\` (\`align_top\`, \`distribute_h\`, \`snap_grid\`) so every pixel lines up.
- **Hitbox & Touch Ergonomics:**
  - Minimum button hitbox: \`28 x 18px\` (primary CTAs \`80-120 x 22-28px\`, square icon buttons \`24 x 24px\`).
  - Never overlap interactive controls (\`button\`, \`input\`) — verify with \`studio_capture_preview(overlay: "hitboxes")\`.
- **Typography Hierarchy & Contrast (WCAG >= 4.5:1):**
  - Page Title: \`scale: 1.5-1.8\`, high-contrast \`#f8fafc\` or theme accent (\`#f5d27a\`, \`#22d3ee\`) with \`shadow: true\`.
  - Section / Card Title: \`scale: 1.0-1.2\`, crisp white \`#ffffff\`.
  - Price / Stat / Caption: \`scale: 0.85-0.95\`, muted tint (\`#cbd5e1\` / \`#a99ec2\`, still >= 4.5:1 over dark surface).
  - Never place dark gray (\`#555\` / \`&8\`) text on dark obsidian panels — unreadable in 3D world lighting.
- **Tactile Polish Checklist:**
  - Assign **both** \`image\` and \`hoverImage\` (from \`art_generate_ui_kit\`) + \`hoverScale: 1.04-1.06\` and subtle \`hoverSound\` on buttons.
  - Give primary call-to-action buttons (Buy / Confirm / Play) the \`button_accent_normal\` / \`button_accent_hover\` pair, and secondary actions \`button_normal\` / \`button_hover\`.
  - Add smooth entrance motion with \`gui_set_animation\` (\`target: "menu"\`, \`preset: "fade"\` or \`"pop"\`).
- **SVG & Texture Crispness in Minecraft:**
  - Render GUI graphics at \`detail: 2\` (or \`scale: 2\`). Avoid sub-1px hairlines or tiny text inside SVGs — they blur when projected as Java text/item displays or scaled on mobile Bedrock screens.
  - Bedrock control budget: keep each menu under ~120 controls (checked automatically by \`validate_project\`).

## 2. HUD Canvas Coordinates & Safe Zones (480 x 270)
- Screen resolution: **480 x 270** Bedrock GUI units.
- Keep bottom-center **x=140..340, y=220..270** clear for the vanilla hotbar + EXP bar (unless replacing \`widgets.png\` or hiding \`exp\`).
- Keep **top-center x=180..300, y=0..24** clear for Bedrock mobile touch buttons (or configure \`nameplate_mobile_offset\`).
- Layer cleanly: Background panel (\`layer: 100\`) -> Head / Icons / Bars (\`layer: 101\`) -> Shadowed Text (\`layer: 102+\`).
- Always enable \`shadow: true\` on HUD text so labels remain legible against bright sky, snow, or desert biomes.
- Verify with \`studio_capture_preview(overlay: "safezones")\` and \`hud_validate\`.

## 3. Curated Theme Directions (\`art_generate_ui_kit\`)
Do not guess the theme: \`gui_design_brief\` asks the user (form or chat) and returns it.
0. **\`bedrock_ore\`:** The new Bedrock UI look: flat charcoal \`#313233\` / \`#48494a\`, 1 px dark outline \`#1e1e1f\`, square corners, green primary \`#3c8527\`, white text. Matches GUI Studio's own panels and UI Presets.
1. **\`dark_fantasy\`:** Obsidian purple \`#0f0b1a\`, ornate gold trim \`#e2b959\`, corner gems, warm ivory text \`#f7f3e8\`.
2. **\`cyberpunk\`:** Deep navy \`#09101d\`, chamfered corners + \`cyber_brackets\`, scanlines, electric cyan \`#22d3ee\` + rose danger \`#fb7185\`.
3. **\`anime_glass\`:** Translucent slate frost \`#162038d9\`, soft sky border \`#93c5fd\`, pastel pink accent \`#f472b6\`, generous \`10-14px\` spacing.
4. **\`cozy_pixel\`:** Warm walnut wood grain \`#251b14\`, crisp bevel pixel borders \`#8c6947\`, honey gold accent \`#f5b841\`.
5. **\`esports_minimal\`:** Matte charcoal \`#101319\`, crisp 2px left accent stripe \`#38bdf8\`, tight clean alignment, zero clutter.
6. **\`parchment_rpg\`:** Aged bronze/parchment \`#2a2018\`, ornate brass corners \`#f0c46c\`, warm cream typography \`#fff6e0\`.

## 4. Mandatory Quality Loop
1. \`studio_status\` -> inspect live workspace.
2. Generate cohesive textures (\`art_generate_ui_kit\` / \`art_render_svg\` / \`art_generate_bar_set\`).
3. Assemble via \`gui_batch_elements\` / \`hud_batch_elements\` -> read the inline \`designAudit\` immediately and fix until \`score >= 85\`.
4. Run \`gui_review_menu\` (or \`hud_validate\`), then call \`studio_capture_preview(overlay: "hitboxes"|"safezones")\` and final \`studio_capture_preview(overlay: "none")\` to verify with your own eyes.
`;

function loadGuiNormalized(projectId) {
  if (!projectId) throw new Error('project_id is required when GUI Studio is not open');
  const rec = guiStorage.getProject(projectId);
  const data = normalizeProject(rec.data);
  return { rec, data };
}

function loadDlgNormalized(projectId) {
  if (!projectId) throw new Error('project_id is required when Dialogue Studio is not open');
  const rec = dlgStorage.getProject(projectId);
  const data = normalizeDlgProject(rec.data);
  return { rec, data };
}

async function resolveDlgLiveContext(args) {
  const st = await getLiveStatus();
  if (!st.live || st.workspace !== 'dlg') return null;
  const cur = await callLive('studio.status', {});
  if (args?.project_id && cur.projectId && args.project_id !== cur.projectId) {
    return null;
  }
  if (args?.project_id && !cur.projectId) {
    return null;
  }
  return cur;
}

function findMenu(data, menuId) {
  const m = data.menus.find((x) => x.id === menuId);
  if (!m) throw new Error(`Menu not found: ${menuId}`);
  return m;
}

function stripGuiImages(data) {
  const images = {};
  for (const [id, im] of Object.entries(data.images || {})) {
    images[id] = { name: im.name, w: im.w, h: im.h, res: im.res, hasData: !!im.data };
  }
  return { ...data, images };
}

function stripHudImages(data) {
  return {
    ...data,
    widgetsImageData: data.widgetsImageData ? '[omitted base64 PNG]' : null,
    elements: (data.elements || []).map((el) => ({
      ...el,
      imageData: el.imageData ? `[omitted PNG (${el.size?.[0] || '?'}x${el.size?.[1] || '?'})]` : null,
      animFrames: Array.isArray(el.animFrames) && el.animFrames.length ? `[${el.animFrames.length} frames]` : [],
      slicedImages: Array.isArray(el.slicedImages) && el.slicedImages.length ? `[${el.slicedImages.length} slices]` : [],
    })),
  };
}

async function resolveGuiLiveContext(args) {
  const st = await getLiveStatus();
  if (!st.live || st.workspace !== 'gui') return null;
  const cur = await callLive('studio.status', {});
  if (args?.project_id && cur.projectId && args.project_id !== cur.projectId) {
    return null;
  }
  if (args?.project_id && !cur.projectId) {
    return null;
  }
  return cur;
}

async function resolveHudLiveContext(args) {
  const st = await getLiveStatus();
  if (!st.live || st.workspace !== 'hud') return null;
  const cur = await callLive('studio.status', {});
  if (args?.project_id && cur.projectId && args.project_id !== cur.projectId) {
    return null;
  }
  if (args?.project_id && !cur.projectId) {
    return null;
  }
  return cur;
}

async function attachArtwork(art, attach, extra = {}) {
  if (!attach || typeof attach !== 'object' || !attach.target) return null;
  const target = String(attach.target);
  const st = await getLiveStatus();

  if (target === 'hud_new' || target === 'hud_new_anim') {
    const isAnim = target === 'hud_new_anim' || (Array.isArray(extra.animFrames) && extra.animFrames.length > 1);
    const elSpec = {
      type: 'image',
      name: attach.name || (isAnim ? 'Animated Sprite' : 'Custom Graphic'),
      group: attach.group,
      anchor_from: attach.anchor_from || 'top_left',
      anchor_to: attach.anchor_to || attach.anchor_from || 'top_left',
      offset: attach.offset || [8, 8],
      size: attach.size || [art.width, art.height],
      layer: attach.layer != null ? attach.layer : 100,
      props: {
        imageData: extra.previewFrame || art.dataUrl,
        imageName: `${slugNs(attach.name || 'art', 'art')}.png`,
        ...(isAnim ? {
          animFrames: extra.animFrames,
          animFps: extra.fps || 10,
          animFrameSize: [art.width, art.height],
        } : {}),
      },
    };
    if (st.live && st.workspace === 'hud' && (!attach.project_id)) {
      return await callLive('hud.add_element', elSpec);
    }
    if (!attach.project_id) throw new Error('project_id required in attach_to when HUD Studio is not open live');
    const rec = hudStorage.getProject(attach.project_id);
    const data = { ...newHudProjectData(), ...(rec.data || {}) };
    const el = newHudElement('image', { ...elSpec, ...elSpec.props, namespace: data.namespace }, data.elements, data.currentGroup);
    data.elements.push(el);
    hudStorage.updateProject(rec._id, rec.name, data);
    return { id: el.id, name: el.name, attachedTo: 'hud_offline' };
  }

  if (target === 'hud_element') {
    const patch = extra.animFrames
      ? { imageData: extra.previewFrame, animFrames: extra.animFrames, animFps: extra.fps || 10, animFrameSize: [art.width, art.height], size: attach.size || [art.width, art.height] }
      : extra.barSlices
        ? { slicedImages: extra.barSlices, barType: attach.barType || 'custom', barMaxSize: attach.size || [art.width, art.height], size: attach.size || [art.width, art.height] }
        : { imageData: art.dataUrl, size: attach.size || [art.width, art.height] };
    if (st.live && st.workspace === 'hud' && !attach.project_id) {
      return await callLive('hud.update_element', { element_id: attach.element_id, patch });
    }
    const rec = hudStorage.getProject(attach.project_id);
    const data = rec.data;
    const el = (data.elements || []).find((e) => e.id === Number(attach.element_id));
    if (!el) throw new Error(`HUD element not found: ${attach.element_id}`);
    Object.assign(el, patch);
    hudStorage.updateProject(rec._id, rec.name, data);
    return { id: el.id, name: el.name, attachedTo: 'hud_element_offline' };
  }

  if (target === 'hud_new_bar' && extra.barSlices) {
    const spec = {
      type: 'bar',
      name: attach.name || `Custom Bar`,
      group: attach.group,
      anchor_from: attach.anchor_from || 'top_left',
      anchor_to: attach.anchor_to || attach.anchor_from || 'top_left',
      offset: attach.offset || [8, 24],
      size: attach.size || [art.width, art.height],
      layer: attach.layer != null ? attach.layer : 101,
      props: {
        barType: attach.barType || 'custom',
        barCustomPapi: attach.barCustomPapi || '%player_health%',
        barCustomMax: attach.barCustomMax || '%player_max_health%',
        barMaxSize: attach.size || [art.width, art.height],
        barMinSize: [3, (attach.size && attach.size[1]) || art.height],
        slicedImages: extra.barSlices,
        previewStep: 16,
      },
    };
    if (st.live && st.workspace === 'hud' && !attach.project_id) {
      return await callLive('hud.add_element', spec);
    }
    const rec = hudStorage.getProject(attach.project_id);
    const data = { ...newHudProjectData(), ...(rec.data || {}) };
    const el = newHudElement('bar', { ...spec, ...spec.props, namespace: data.namespace }, data.elements, data.currentGroup);
    data.elements.push(el);
    hudStorage.updateProject(rec._id, rec.name, data);
    return { id: el.id, name: el.name, attachedTo: 'hud_bar_offline' };
  }

  if (target === 'hud_widgets') {
    if (st.live && st.workspace === 'hud' && !attach.project_id) {
      return await callLive('hud.set_widgets', { imageData: art.dataUrl });
    }
    const rec = hudStorage.getProject(attach.project_id);
    const data = rec.data || newHudProjectData();
    data.widgetsImageData = art.dataUrl;
    hudStorage.updateProject(rec._id, rec.name, data);
    return { attachedTo: 'hud_widgets_offline' };
  }

  if (target === 'gui_image' || target === 'gui_new_image' || target === 'gui_button') {
    const detail = attach.detail || 1;
    const imgMeta = {
      name: `${slug(attach.name || 'art', 'art')}.png`,
      data: art.dataUrl,
      w: Math.max(1, Math.round(art.width / detail)),
      h: Math.max(1, Math.round(art.height / detail)),
      res: detail,
    };
    const isLiveGui = st.live && st.workspace === 'gui' && !attach.project_id;
    let imageId;
    if (isLiveGui) {
      const added = await callLive('gui.add_image', imgMeta);
      imageId = added.image_id;
      if (target === 'gui_new_image' && attach.menu_id) {
        await callLive('gui.add_element', {
          menu_id: attach.menu_id,
          type: 'image',
          name: attach.name,
          x: attach.x,
          y: attach.y,
          w: attach.w || imgMeta.w,
          h: attach.h || imgMeta.h,
          props: { image: imageId, detail },
        });
      } else if (target === 'gui_button' && attach.menu_id && attach.element_id) {
        const patch = attach.hover ? { hoverImage: imageId } : { image: imageId, detail };
        await callLive('gui.update_element', { menu_id: attach.menu_id, element_id: attach.element_id, patch });
      }
      return { image_id: imageId, attachedTo: 'gui_live', ...imgMeta, data: undefined };
    }
    const { rec, data } = loadGuiNormalized(attach.project_id);
    imageId = addImage(data, imgMeta);
    if (target === 'gui_new_image' && attach.menu_id) {
      const m = findMenu(data, attach.menu_id);
      const el = newElement('image', m);
      Object.assign(el, {
        name: attach.name || el.name,
        x: attach.x != null ? attach.x : el.x,
        y: attach.y != null ? attach.y : el.y,
        w: attach.w || imgMeta.w,
        h: attach.h || imgMeta.h,
        image: imageId,
        detail,
      });
      m.elements.push(el);
    } else if (target === 'gui_button' && attach.menu_id && attach.element_id) {
      const m = findMenu(data, attach.menu_id);
      const el = m.elements.find((e) => e.id === attach.element_id);
      if (el) Object.assign(el, attach.hover ? { hoverImage: imageId } : { image: imageId, detail });
    }
    guiStorage.updateProject(rec._id, rec.name, normalizeProject(data));
    return { image_id: imageId, attachedTo: 'gui_offline', w: imgMeta.w, h: imgMeta.h };
  }

  return null;
}

/* ───────── Pixel Studio for AI (pixel_*, pixel_engine.mjs) ───────── */

const DLG_SLOTS = ['dialogueBg', 'portraitFrame', 'avatar', 'nameplate', 'answerBg'];

function pixelInfo(c) {
  return {
    canvas_id: c.id, name: c.name, w: c.w, h: c.h, fps: c.fps, frames: c.frames.length,
    layers: c.layers.map((L, i) => ({ index: i, name: L.name, visible: L.visible, opacity: L.opacity, lock: !!L.lock })),
    selection: c.sel ? { x: c.sel.x, y: c.sel.y, w: c.sel.w, h: c.sel.h, shaped: !!c.sel.mask } : null,
  };
}
/** result with a zoomed picture of the canvas for the AI to look at */
function pixelWithPreview(c, info, opts = {}) {
  if (opts.preview === false) return info;
  const pv = Pixel.previewPng(c, { size: opts.size, frame: opts.frame });
  return {
    _mcpContent: [
      { type: 'image', data: pv.png.toString('base64'), mimeType: 'image/png' },
      { type: 'text', text: JSON.stringify({ ...info, preview: `${pv.w}x${pv.h} (each pixel ${pv.scale}x${pv.scale}, see-through shown as a checkerboard)` }, null, 2) },
    ],
  };
}
async function pixelHudData(projectId) {
  const live = await resolveHudLiveContext({ project_id: projectId });
  if (live && (!projectId || projectId === live.projectId)) {
    const res = await callLive('hud.get_project', { include_images: true });
    return { live: true, data: res.data || {} };
  }
  if (!projectId) throw new Error('project_id is required when HUD Studio is not open');
  const rec = hudStorage.getProject(projectId);
  return { live: false, rec, data: { ...newHudProjectData(), ...(rec.data || {}) } };
}
async function pixelGuiData(projectId) {
  const live = await resolveGuiLiveContext({ project_id: projectId });
  if (live) return { live: true, data: (await callLive('gui.get_project', {})).data };
  const { rec, data } = loadGuiNormalized(projectId);
  return { live: false, rec, data };
}
async function pixelDlgData(projectId) {
  const live = await resolveDlgLiveContext({ project_id: projectId });
  if (live) return { live: true, data: (await callLive('dlg.get_project', {})).data };
  const { rec, data } = loadDlgNormalized(projectId);
  return { live: false, rec, data };
}
const pixelDocFits = (doc, image) => !!(doc && doc.v === 1 && (!doc.hash || !image || doc.hash === Pixel.hashStr(image)));
const findGuiElement = (data, menuId, elementId) => {
  for (const m of data.menus || []) {
    if (menuId && m.id !== menuId) continue;
    const e = (m.elements || []).find((x) => x.id === String(elementId));
    if (e) return { m, e };
  }
  throw new Error(`GUI element not found: ${elementId}${menuId ? ` on ${menuId}` : ''}`);
};

async function pixelCanvasFrom(from, base) {
  const open = (urls, extra = {}) => Pixel.createCanvas({ ...base, ...extra, frames: urls.map((u) => Pixel.dataUrlToRgba(u)) });
  if (from.data_url) return open([from.data_url]);
  if (from.file_path) return Pixel.createCanvas({ ...base, name: base.name || path.basename(String(from.file_path)).replace(/\.[^.]+$/, ''), frames: [Pixel.fileToRgba(String(from.file_path))] });
  if (from.hud_element_id != null) {
    const { data } = await pixelHudData(from.project_id);
    const el = (data.elements || []).find((e) => Number(e.id) === Number(from.hud_element_id));
    if (!el) throw new Error(`HUD element not found: ${from.hud_element_id}`);
    if (!el.imageData) throw new Error(`HUD element ${el.id} has no picture`);
    const name = base.name || String(el.imageName || el.name || 'pixel').replace(/\.png$/i, '');
    if (pixelDocFits(el.pixelDoc, el.imageData)) return Pixel.createCanvas({ ...base, name, doc: el.pixelDoc });
    const urls = el.type === 'image' && Array.isArray(el.animFrames) && el.animFrames.length > 1 ? el.animFrames : [el.imageData];
    return open(urls, { name, fps: el.animFps });
  }
  if (from.gui_image_id || from.gui_element_id) {
    const { data } = await pixelGuiData(from.project_id);
    let imageId = from.gui_image_id, el = null;
    if (from.gui_element_id) { el = findGuiElement(data, from.menu_id, from.gui_element_id).e; imageId = el.image; }
    const im = (data.images || {})[imageId];
    if (!im || !im.data) throw new Error(`GUI image not found: ${imageId || '(element has no picture)'}`);
    const name = base.name || String(im.name || imageId).replace(/\.[a-z0-9]+$/i, '');
    if (el && pixelDocFits(el.pixelDoc, im.data)) return Pixel.createCanvas({ ...base, name, doc: el.pixelDoc });
    const urls = [im.data].concat(el && Array.isArray(el.frames) ? el.frames.map((id) => data.images[id] && data.images[id].data).filter(Boolean) : []);
    return open(urls, { name, fps: el && el.fps });
  }
  if (from.dlg_texture) {
    const slot = String(from.dlg_texture);
    if (!DLG_SLOTS.includes(slot)) throw new Error(`dlg_texture: ${DLG_SLOTS.join(' | ')}`);
    const { data } = await pixelDlgData(from.project_id);
    const url = data.customTextures && data.customTextures[slot];
    if (!url) throw new Error(`This dialogue has no own ${slot} picture yet (it uses the theme). Start from a blank canvas or a starter.`);
    const doc = data.pixelDocs && data.pixelDocs[slot];
    if (pixelDocFits(doc, url)) return Pixel.createCanvas({ ...base, name: base.name || slot, doc });
    return open([url], { name: base.name || slot });
  }
  throw new Error('from needs one of: data_url, file_path, hud_element_id, gui_image_id, gui_element_id, dlg_texture');
}

async function pixelPlaceOne(t, c, n, args, many) {
  const r = Pixel.toStudioResult(c);
  const anim = r.frames.length > 1;
  const name = slugNs(!many && args.name ? args.name : c.name, 'pixel');

  if (t === 'hud_image' || t === 'hud_bar') {
    const bar = t === 'hud_bar';
    const dir = args.bar_direction || 'left';
    const off = Array.isArray(args.offset) ? args.offset : [8, bar ? 24 : 8];
    const spec = {
      type: bar ? 'bar' : 'image',
      name,
      group: args.group,
      anchor_from: args.anchor_from || 'top_left',
      anchor_to: args.anchor_from || 'top_left',
      offset: bar ? [off[0], off[1] + 12 * n] : [off[0] + 8 * n, off[1] + 8 * n],
      size: args.size || [c.w, c.h],
      layer: args.layer != null ? args.layer : bar ? 101 : 100,
      props: bar ? {
        barType: args.bar_type || 'hp',
        ...(args.bar_type === 'custom' ? { barCustomPapi: args.bar_papi || '%player_health%', barCustomMax: args.bar_max || '%player_max_health%' } : {}),
        sliceDirection: dir,
        imageData: r.data,
        slicedImages: Pixel.sliceBar(c, dir),
        barMaxSize: [c.w, c.h],
        barMinSize: [Math.max(1, Math.round(c.w / 16)), c.h],
        previewStep: 16,
        pixelDoc: r.doc,
      } : {
        imageData: r.data,
        imageName: name,
        ...(anim ? { animFrames: r.frames, animFrameSize: [c.w, c.h], animFps: c.fps } : {}),
        pixelDoc: r.doc,
      },
    };
    const live = await resolveHudLiveContext(args);
    if (live && (!args.project_id || args.project_id === live.projectId)) {
      if (!bar) spec.props.texturePath = `textures/${live.namespace || 'custom_hud'}/${name}`;
      const el = await callLive('hud.add_element', spec);
      markMutated('hud');
      return { canvas_id: c.id, element_id: el.id, name: el.name, type: spec.type, frames: r.frames.length, layersKept: !!r.doc, attachedTo: 'hud_live' };
    }
    if (!args.project_id) throw new Error('project_id is required when HUD Studio is not open');
    const rec = hudStorage.getProject(args.project_id);
    const data = { ...newHudProjectData(), ...(rec.data || {}) };
    const el = newHudElement(spec.type, { ...spec, ...spec.props, namespace: data.namespace }, data.elements, data.currentGroup);
    data.elements.push(el);
    hudStorage.updateProject(rec._id, rec.name, data);
    markMutated('hud');
    return { canvas_id: c.id, element_id: el.id, name: el.name, type: spec.type, frames: r.frames.length, layersKept: !!r.doc, attachedTo: 'hud_offline', project_id: rec._id };
  }

  if (t === 'hud_element') {
    if (args.element_id == null) throw new Error('element_id is required');
    const { live, rec, data } = await pixelHudData(args.project_id);
    const el = (data.elements || []).find((e) => Number(e.id) === Number(args.element_id));
    if (!el) throw new Error(`HUD element not found: ${args.element_id}`);
    let patch;
    if (el.type === 'bar') {
      patch = { imageData: r.data, slicedImages: Pixel.sliceBar(c, el.sliceDirection || 'left'), barMaxSize: [c.w, c.h], size: args.size || [c.w, c.h], pixelDoc: r.doc };
    } else if (el.type === 'image') {
      let old = el.animFrameSize;
      if (!old && el.imageData) { try { const s = readPngSize(Buffer.from(String(el.imageData).split(',')[1] || '', 'base64')); old = [s.w, s.h]; } catch (_) { old = null; } }
      const follows = !old || (el.size && el.size[0] === old[0] && el.size[1] === old[1]);
      patch = { imageData: r.data, pixelDoc: r.doc, animFrames: anim ? r.frames : [], ...(anim ? { animFrameSize: [c.w, c.h], animFps: c.fps } : {}) };
      if (args.size) patch.size = args.size; else if (follows) patch.size = [c.w, c.h];
    } else throw new Error(`HUD element ${el.id} is a ${el.type}: only image and bar elements have a picture`);
    markMutated('hud');
    if (live) {
      await callLive('hud.update_element', { element_id: el.id, patch });
      return { canvas_id: c.id, element_id: el.id, updated: el.type, attachedTo: 'hud_live' };
    }
    Object.assign(el, patch);
    hudStorage.updateProject(rec._id, rec.name, data);
    return { canvas_id: c.id, element_id: el.id, updated: el.type, attachedTo: 'hud_offline' };
  }

  if (t === 'gui_image' || t === 'gui_element') {
    const metas = r.frames.map((d, i) => ({ name: `${name}${i ? '_' + (i + 1) : ''}.png`, data: d, w: c.w, h: c.h, res: 1 }));
    const live = await resolveGuiLiveContext(args);
    markMutated('gui');
    if (live) {
      const ids = [];
      for (const m of metas) ids.push((await callLive('gui.add_image', m)).image_id);
      const props = { image: ids[0], detail: 1, frames: ids.slice(1, 64), ...(anim ? { fps: c.fps } : {}), pixelDoc: r.doc, gen: null };
      if (t === 'gui_element') {
        if (!args.menu_id || args.element_id == null) throw new Error('menu_id and element_id are required');
        await callLive('gui.update_element', { menu_id: args.menu_id, element_id: String(args.element_id), patch: props });
        return { canvas_id: c.id, image_id: ids[0], element_id: String(args.element_id), frames: ids.length, attachedTo: 'gui_live' };
      }
      if (!args.menu_id) return { canvas_id: c.id, image_id: ids[0], frame_image_ids: ids.slice(1), attachedTo: 'gui_live', note: 'Image added; pass menu_id to also place it on a page.' };
      const el = await callLive('gui.add_element', {
        menu_id: args.menu_id, type: 'image', name,
        ...(args.x != null ? { x: args.x + 8 * n } : {}), ...(args.y != null ? { y: args.y + 8 * n } : {}),
        w: c.w, h: c.h, props,
      });
      return { canvas_id: c.id, image_id: ids[0], element_id: el.id, frames: ids.length, attachedTo: 'gui_live' };
    }
    const { rec, data } = loadGuiNormalized(args.project_id);
    const ids = metas.map((m) => addImage(data, m));
    const props = { image: ids[0], detail: 1, frames: ids.slice(1, 64), ...(anim ? { fps: c.fps } : {}), pixelDoc: r.doc, gen: null };
    let elementId = null;
    if (t === 'gui_element') {
      if (args.element_id == null) throw new Error('element_id is required');
      const { e } = findGuiElement(data, args.menu_id, args.element_id);
      Object.assign(e, props);
      elementId = e.id;
    } else if (args.menu_id) {
      const m = findMenu(data, args.menu_id);
      const el = newElement('image', m);
      Object.assign(el, { name, w: c.w, h: c.h, ...props });
      if (args.x != null) el.x = args.x + 8 * n;
      if (args.y != null) el.y = args.y + 8 * n;
      m.elements.push(el);
      elementId = el.id;
    }
    guiStorage.updateProject(rec._id, rec.name, normalizeProject(data));
    return { canvas_id: c.id, image_id: ids[0], element_id: elementId, frames: ids.length, attachedTo: 'gui_offline', project_id: rec._id };
  }

  if (t === 'dlg_texture') {
    const slot = many ? (DLG_SLOTS.includes(c.name) ? c.name : null) : (args.slot || (DLG_SLOTS.includes(c.name) ? c.name : null));
    if (!slot) throw new Error(`slot is required: ${DLG_SLOTS.join(' | ')} (with several canvases, name each canvas after its slot)`);
    if (!DLG_SLOTS.includes(slot)) throw new Error(`slot: ${DLG_SLOTS.join(' | ')}`);
    if (anim) throw new Error('Dialogue pictures are still pictures: use a canvas with one frame');
    const live = await resolveDlgLiveContext(args);
    markMutated('dlg');
    if (live) {
      await callLive('dlg.set_textures', { textures: { [slot]: r.data }, docs: { [slot]: r.doc } });
      return { canvas_id: c.id, slot, attachedTo: 'dlg_live' };
    }
    const { rec, data } = loadDlgNormalized(args.project_id);
    data.customTextures[slot] = r.data;
    data.pixelDocs = { ...(data.pixelDocs || {}) };
    if (r.doc) data.pixelDocs[slot] = r.doc; else delete data.pixelDocs[slot];
    if (slot === 'avatar') data.avatarId = data.id;
    dlgStorage.updateProject(rec._id, data.id, data);
    return { canvas_id: c.id, slot, attachedTo: 'dlg_offline', project_id: rec._id };
  }
  throw new Error('target: hud_image | hud_bar | hud_element | gui_image | gui_element | dlg_texture');
}

async function handlePixelTool(name, args) {
  switch (name) {
    case 'pixel_canvas': {
      const act = String(args.action || '');
      if (act === 'list') return { canvases: Pixel.listCanvases(), note: 'Canvases live while this MCP server runs; pixel_place saves them into a project (with layers).' };
      if (act === 'create') {
        const base = { name: args.name, w: args.w, h: args.h, fps: args.fps, background: args.background, starter: args.starter, starter_color: args.starter_color };
        const c = args.from && typeof args.from === 'object' ? await pixelCanvasFrom(args.from, base) : Pixel.createCanvas(base);
        return pixelWithPreview(c, { created: true, ...pixelInfo(c) }, { preview: args.preview });
      }
      const c = Pixel.getCanvas(args.canvas_id);
      if (act === 'get') {
        const rv = Pixel.reviewCanvas(c);
        return pixelWithPreview(c, { ...pixelInfo(c), colours: rv.colours, topColours: rv.topColours }, { preview: args.preview });
      }
      if (act === 'delete') { Pixel.deleteCanvas(c.id); return { deleted: c.id }; }
      if (act === 'duplicate') { const d = Pixel.duplicateCanvas(c.id, args.name); return pixelInfo(d); }
      if (act === 'rename') { c.name = String(args.name || c.name); return pixelInfo(c); }
      if (act === 'resize') { Pixel.resizeCanvas(c, args.w || c.w, args.h || c.h, args.anchor); return pixelWithPreview(c, pixelInfo(c), { preview: args.preview }); }
      if (act === 'scale') { Pixel.scaleCanvas(c, Number(args.factor) === 0.5 ? 0.5 : 2); return pixelWithPreview(c, pixelInfo(c), { preview: args.preview }); }
      throw new Error('action: create | list | get | duplicate | delete | rename | resize | scale');
    }
    case 'pixel_draw': {
      const c = Pixel.getCanvas(args.canvas_id);
      const defaults = {};
      if (args.layer != null) defaults.layer = args.layer;
      if (args.frame != null) defaults.frame = args.frame;
      const log = Pixel.applyOps(c, args.ops, defaults);
      const rv = Pixel.reviewCanvas(c);
      return pixelWithPreview(c, { canvas_id: c.id, w: c.w, h: c.h, applied: log, colours: rv.colours, hints: rv.findings.filter((f) => f.level !== 'info').map((f) => f.text) }, { preview: args.preview, size: args.preview_size, frame: args.frame });
    }
    case 'pixel_layers': {
      const c = Pixel.getCanvas(args.canvas_id);
      const res = Pixel.layerAction(c, args);
      return { ...res, ...pixelInfo(c) };
    }
    case 'pixel_palette': {
      const act = String(args.action || '');
      if (act === 'ramp') {
        if (!args.base) throw new Error('base colour is required');
        const ramp = Pixel.makeRamp(args.base, args.count, args.hue_shift !== false);
        return { base: args.base, ramp, use: 'darkest → lightest. Shadow with the darker ones, light from the top left with the lighter ones; outline with the darkest.' };
      }
      if (act === 'presets') return { palettes: Pixel.PALETTES };
      if (act === 'starters') return { starters: Object.fromEntries(Object.entries(Pixel.STARTERS).map(([k, v]) => [k, v.label])) };
      if (act === 'analyze') { const rv = Pixel.reviewCanvas(Pixel.getCanvas(args.canvas_id)); return { colours: rv.colours, topColours: rv.topColours }; }
      throw new Error('action: ramp | presets | analyze | starters');
    }
    case 'pixel_review': {
      const c = Pixel.getCanvas(args.canvas_id);
      const rv = Pixel.reviewCanvas(c, args.purpose || 'icon');
      return pixelWithPreview(c, { canvas_id: c.id, ...rv }, {});
    }
    case 'pixel_place': {
      const ids = Array.isArray(args.canvas_ids) && args.canvas_ids.length ? args.canvas_ids : args.canvas_id ? [args.canvas_id] : [];
      if (!ids.length) throw new Error('canvas_id or canvas_ids is required');
      const list = ids.map((id) => Pixel.getCanvas(id));
      const placed = [];
      for (const [n, c] of list.entries()) placed.push(await pixelPlaceOne(String(args.target), c, n, args, list.length > 1));
      return { target: args.target, placed, tip: 'The user can double-click the picture (HUD) or use Edit pixels (GUI) / Draw… (Dialogue) to keep drawing in Pixel Studio.' };
    }
    case 'pixel_studio': {
      const st = await getLiveStatus();
      if (!st.live) throw new Error('KaizerHUD Studio must be open to use its Pixel Studio window');
      if (args.action === 'read') {
        const res = await callLive('pixel.read', {});
        if (!res || !Array.isArray(res.pages) || !res.pages.length) return { open: false, canvases: [], note: 'Pixel Studio is not open in the app.' };
        const made = res.pages.map((p) => (p.doc && pixelDocFits(p.doc, p.data)
          ? Pixel.createCanvas({ name: p.name, doc: p.doc })
          : Pixel.createCanvas({ name: p.name, fps: p.fps, frames: (p.frames && p.frames.length ? p.frames : [p.data]).map((u) => Pixel.dataUrlToRgba(u)) })));
        const first = made[0];
        return pixelWithPreview(first, { open: true, canvases: made.map(pixelInfo) }, {});
      }
      if (args.action === 'open') {
        const ids = Array.isArray(args.canvas_ids) ? args.canvas_ids : [];
        if (!ids.length) throw new Error('canvas_ids is required');
        const pages = ids.map((id) => {
          const c = Pixel.getCanvas(id), r = Pixel.toStudioResult(c);
          return { name: c.name, data: r.data, frames: r.frames, fps: r.fps, doc: r.doc, slot: DLG_SLOTS.includes(c.name) ? c.name : null };
        });
        const res = await callLive('pixel.open', { pages, title: args.title });
        return { ...res, note: 'The pictures are open in the app. The user saves them into the open workspace with the Save button there.' };
      }
      throw new Error('action: open | read');
    }
    default:
      throw new Error(`Unknown pixel tool: ${name}`);
  }
}

async function handleToolCall(name, args = {}) {
  if (name.startsWith('pixel_')) return handlePixelTool(name, args);
  switch (name) {
    // ───────── 1. Studio Live & Vision ─────────
    case 'gui_design_brief': {
      const ws = args.workspace === 'hud' ? 'hud' : 'gui';
      const answers = { ...(args.answers && typeof args.answers === 'object' ? args.answers : {}) };
      const askAll = args.ask_all !== false;
      const mode = ['form', 'chat', 'none'].includes(args.ask) ? args.ask : 'auto';
      const ready = (via, extra = {}) => ({ status: 'ready', via, spec: buildDesignSpec(answers, ws), ...extra });
      let missing = missingQuestions(answers, ws, askAll);
      if (!missing.length || mode === 'none') return ready(missing.length ? 'defaults' : 'answers');

      let formNote = null;
      if ((mode === 'auto' || mode === 'form') && canElicit()) {
        try {
          const intro = ws === 'hud' ? 'A few choices for your HUD' : 'A few choices for your menu';
          const res = await sendServerRequest('elicitation/create', {
            message: `${intro}${args.request ? ` ("${String(args.request).slice(0, 200)}")` : ''}. Pick what you like; anything left empty uses a sensible default.`,
            requestedSchema: elicitationSchema(missing),
          });
          if (res && res.action === 'accept') {
            Object.assign(answers, res.content || {});
            return ready('form');
          }
          if (res && (res.action === 'decline' || res.action === 'cancel')) {
            return {
              status: res.action === 'decline' ? 'declined' : 'cancelled',
              note: 'The user closed the form. Ask in chat only if they still want help choosing; otherwise call again with ask "none" to use defaults.',
              questions: missing,
              askInChat: chatQuestions(missing),
            };
          }
          formNote = 'The form gave no answer, so ask in chat.';
        } catch (err) {
          formNote = `Form not shown (${err.message}), so ask in chat.`;
        }
      } else if (mode === 'form') {
        formNote = 'This client cannot show forms (no elicitation support), so ask in chat.';
      }
      missing = missingQuestions(answers, ws, askAll);
      return {
        status: 'needs_answers',
        via: 'chat',
        ...(formNote ? { note: formNote } : {}),
        instruction: 'Ask the user ALL of these in ONE message (keep the option lists short, in the user\'s language), wait for the reply, then call gui_design_brief again with answers. Do not build anything before that.',
        askInChat: chatQuestions(missing),
        questions: missing,
        known: answers,
      };
    }

    case 'studio_status': {
      const st = await getLiveStatus();
      if (!st.live) {
        return {
          live: false,
          message: 'KaizerHUD Studio desktop app is not open; offline project storage mode active.',
          hudProjectsDir: hudStorage.dir,
          guiProjectsDir: guiStorage.dir,
          dlgProjectsDir: dlgStorage.dir,
        };
      }
      const liveDetails = await callLive('studio.status', {});
      return { live: true, ...st, ...liveDetails };
    }

    case 'studio_switch_workspace': {
      const st = await getLiveStatus();
      if (!st.live) throw new Error('KaizerHUD Studio must be open to switch workspace');
      return await callLive('studio.switch_workspace', { workspace: args.workspace, force: args.force !== false });
    }

    case 'studio_capture_preview': {
      const st = await getLiveStatus();
      if (!st.live) throw new Error('KaizerHUD Studio must be open to capture a live canvas preview');
      const overlay = ['none', 'grid', 'hitboxes', 'safezones', 'all'].includes(args.overlay) ? args.overlay : 'none';
      const shot = await callLive('studio.capture_preview', { scale: args.scale || 2, overlay });
      const b64 = String(shot.dataUrl || '').replace(/^data:image\/\w+;base64,/, '');
      if (!b64) throw new Error('Empty screenshot returned from studio');
      markPreviewed(shot.workspace || st.workspace);
      return {
        _mcpContent: [
          { type: 'image', data: b64, mimeType: 'image/png' },
          {
            type: 'text',
            text: JSON.stringify({
              workspace: shot.workspace,
              width: shot.width,
              height: shot.height,
              menuId: shot.menuId,
              group: shot.group,
              elementCount: shot.elementCount,
              overlay,
              overlapsDetected: shot.overlapsDetected || 0,
              previewVerified: true,
            }, null, 2),
          },
        ],
      };
    }

    case 'studio_layout_helper': {
      const st = await getLiveStatus();
      const targetWs = args.workspace || (st.live ? st.workspace : 'hud');
      markMutated(targetWs);
      if (st.live && st.workspace === targetWs && !args.project_id) {
        return await callLive('studio.layout', {
          op: args.op,
          element_ids: args.element_ids,
          menu_id: args.menu_id,
          gap: args.gap,
          grid: args.grid,
        });
      }
      if (targetWs === 'gui') {
        const { rec, data } = loadGuiNormalized(args.project_id);
        const m = args.menu_id ? findMenu(data, args.menu_id) : data.menus[0];
        const ids = Array.isArray(args.element_ids) && args.element_ids.length ? new Set(args.element_ids) : null;
        const subset = ids ? m.elements.filter((e) => ids.has(e.id)) : m.elements;
        applyLayoutOp(subset, args.op, { mode: 'gui', gap: args.gap, grid: args.grid, canvas_width: m.width, canvas_height: m.height });
        guiStorage.updateProject(rec._id, rec.name, normalizeProject(data));
        return { updated: subset.length, menu_id: m.id, op: args.op };
      }
      const rec = hudStorage.getProject(args.project_id);
      const data = { ...newHudProjectData(), ...(rec.data || {}) };
      const ids = Array.isArray(args.element_ids) && args.element_ids.length ? new Set(args.element_ids.map(Number)) : null;
      const subset = ids ? data.elements.filter((e) => ids.has(Number(e.id))) : data.elements.filter((e) => (e.group || 'Main') === (data.currentGroup || 'Main'));
      applyLayoutOp(subset, args.op, { mode: 'hud', gap: args.gap, grid: args.grid, canvas_width: 480, canvas_height: 270 });
      hudStorage.updateProject(rec._id, rec.name, data);
      return { updated: subset.length, op: args.op };
    }

    case 'studio_undo': {
      const st = await getLiveStatus();
      if (!st.live) throw new Error('KaizerHUD Studio must be open to run Undo');
      return await callLive('studio.undo', {});
    }

    case 'studio_redo': {
      const st = await getLiveStatus();
      if (!st.live) throw new Error('KaizerHUD Studio must be open to run Redo');
      return await callLive('studio.redo', {});
    }

    case 'studio_save': {
      const st = await getLiveStatus();
      if (!st.live) throw new Error('KaizerHUD Studio must be open to Save');
      return await callLive('studio.save', { name: args.name });
    }

    // ───────── 2. Creative Art Engine ─────────
    case 'art_render_svg': {
      const st = await getLiveStatus();
      if (!st.live) {
        throw new Error('art_render_svg requires KaizerHUD Studio to be open (WebView SVG rasterizer). Use art_compose_layers or art_draw_pixel_art in offline mode.');
      }
      const scale = Math.max(1, Math.min(4, Math.round(Number(args.scale) || (st.workspace === 'gui' ? 2 : 1))));
      const rendered = await callLive('art.render_svg', {
        svg: args.svg,
        width: Number(args.width),
        height: Number(args.height),
        scale,
        crisp: !!args.crisp,
      });
      const attached = await attachArtwork(rendered, args.attach_to);
      return { width: rendered.width, height: rendered.height, dataUrl: attached ? '[attached]' : rendered.dataUrl, attached };
    }

    case 'art_draw_pixel_art': {
      const art = drawPixelArt(args);
      const attached = await attachArtwork(art, args.attach_to);
      return { width: art.width, height: art.height, bytes: art.bytes, dataUrl: attached ? '[attached]' : art.dataUrl, attached };
    }

    case 'art_compose_layers': {
      const art = composeLayers(args);
      const attached = await attachArtwork(art, args.attach_to);
      return { width: art.width, height: art.height, bytes: art.bytes, dataUrl: attached ? '[attached]' : art.dataUrl, attached };
    }

    case 'art_generate_bar_set': {
      const res = generateBarSet(args);
      const barSlices = res.frames.slice(1, res.steps + 1); // HUD expects 16 slices (steps 1..16)
      const attached = await attachArtwork({ width: res.width, height: res.height, dataUrl: res.fullFrame }, args.attach_to, { barSlices });
      return {
        width: res.width,
        height: res.height,
        steps: res.steps,
        sliceCount: barSlices.length,
        variantKeys: Object.keys(res.statusVariants || {}),
        attached,
        ...(attached ? {} : { emptyFrame: res.emptyFrame, slices: barSlices }),
      };
    }

    case 'art_generate_animation': {
      const res = generateAnimation(args);
      const attached = await attachArtwork(
        { width: res.width, height: res.height, dataUrl: res.previewFrame },
        args.attach_to,
        { animFrames: res.animFrames, fps: res.fps, previewFrame: res.previewFrame },
      );
      return {
        width: res.width,
        height: res.height,
        fps: res.fps,
        frameCount: res.frameCount,
        attached,
        ...(attached ? {} : { animFrames: res.animFrames }),
      };
    }

    case 'art_generate_widgets': {
      const art = generateWidgetsHotbar(args);
      let attached = null;
      if (args.apply_to_hud) {
        attached = await attachArtwork(art, { target: 'hud_widgets', project_id: args.project_id });
        markMutated('hud');
      }
      return { width: art.width, height: art.height, bytes: art.bytes, attached, dataUrl: attached ? '[applied to HUD]' : art.dataUrl };
    }

    case 'art_generate_ui_kit': {
      const kit = generateUiKit(args);
      const prefix = slug(args.name_prefix || kit.theme, 'kit');
      if (args.attach_to_project) {
        const liveCtx = await resolveGuiLiveContext(args);
        const attachedPieces = {};
        if (liveCtx) {
          for (const [key, piece] of Object.entries(kit.pieces)) {
            const added = await callLive('gui.add_image', {
              name: `${prefix}_${key}.png`,
              data: piece.dataUrl,
              w: piece.w,
              h: piece.h,
              res: piece.detail,
            });
            attachedPieces[key] = { image_id: added.image_id, w: piece.w, h: piece.h, detail: piece.detail };
          }
          markMutated('gui');
          return {
            theme: kit.theme,
            availableThemes: kit.availableThemes,
            detail: kit.detail,
            tokens: kit.tokens,
            attachedTo: 'gui_live',
            pieces: attachedPieces,
            usageHint: 'Assign pieces.panel.image_id to background image, pieces.card.image_id to cards, pieces.button_normal.image_id + pieces.button_hover.image_id (or button_accent_*) to buttons, and use tokens for high-contrast text.',
          };
        }
        const { rec, data } = loadGuiNormalized(args.project_id);
        for (const [key, piece] of Object.entries(kit.pieces)) {
          const imageId = addImage(data, {
            name: `${prefix}_${key}.png`,
            data: piece.dataUrl,
            w: piece.w,
            h: piece.h,
            res: piece.detail,
          });
          attachedPieces[key] = { image_id: imageId, w: piece.w, h: piece.h, detail: piece.detail };
        }
        guiStorage.updateProject(rec._id, rec.name, normalizeProject(data));
        markMutated('gui');
        return {
          theme: kit.theme,
          availableThemes: kit.availableThemes,
          detail: kit.detail,
          tokens: kit.tokens,
          attachedTo: 'gui_offline',
          project_id: rec._id,
          pieces: attachedPieces,
          usageHint: 'Assign pieces.panel.image_id to background image, pieces.card.image_id to cards, pieces.button_normal.image_id + pieces.button_hover.image_id (or button_accent_*) to buttons, and use tokens for high-contrast text.',
        };
      }
      return {
        theme: kit.theme,
        availableThemes: kit.availableThemes,
        detail: kit.detail,
        tokens: kit.tokens,
        pieces: Object.fromEntries(
          Object.entries(kit.pieces).map(([k, p]) => [k, { w: p.w, h: p.h, texW: p.texW, texH: p.texH, detail: p.detail, dataUrl: p.dataUrl }]),
        ),
      };
    }

    case 'art_import_file': {
      const art = importImageFile(args.file_path);
      const attached = await attachArtwork({ ...art, width: art.width || 64, height: art.height || 64 }, args.attach_to);
      return { fileName: art.fileName, width: art.width, height: art.height, bytes: art.bytes, attached, dataUrl: attached ? '[attached]' : art.dataUrl };
    }

    // ───────── 3. HUD Studio Tools ─────────
    case 'hud_list_projects': {
      const st = await getLiveStatus();
      let liveStatus = null;
      if (st.live && st.workspace === 'hud') {
        liveStatus = await callLive('studio.status', {});
      }
      return {
        projectsDir: hudStorage.dir,
        activeProjectId: liveStatus?.projectId || null,
        projects: hudStorage.listProjects(),
      };
    }

    case 'hud_get_project': {
      const liveCtx = await resolveHudLiveContext(args);
      if (liveCtx && (!args.project_id || args.project_id === liveCtx.projectId)) {
        const res = await callLive('hud.get_project', { include_images: !!args.include_images });
        return args.include_images ? res : { ...res, data: stripHudImages(res.data || {}) };
      }
      if (!args.project_id) throw new Error('project_id required when HUD Studio is not active');
      const rec = hudStorage.getProject(args.project_id);
      return {
        ...rec,
        data: args.include_images ? rec.data : stripHudImages(rec.data || {}),
      };
    }

    case 'hud_create_project': {
      const data = newHudProjectData({
        namespace: args.namespace || args.name,
        nameplatePosition: args.nameplate_position,
        nameplateMobileOffset: args.nameplate_mobile_offset,
      });
      const rec = hudStorage.createProject(args.name, data);
      const st = await getLiveStatus();
      if (st.live && args.open_live !== false) {
        if (st.workspace !== 'hud') await callLive('studio.switch_workspace', { workspace: 'hud', force: true });
        await callLive('hud.open_project', { project_id: rec._id });
      }
      return { _id: rec._id, name: rec.name, namespace: data.namespace, openedLive: !!(st.live && args.open_live !== false) };
    }

    case 'hud_open_project': {
      const st = await getLiveStatus();
      if (!st.live) throw new Error('KaizerHUD Studio must be open to load project into live canvas');
      if (st.workspace !== 'hud') await callLive('studio.switch_workspace', { workspace: 'hud', force: true });
      return await callLive('hud.open_project', { project_id: args.project_id });
    }

    case 'hud_delete_project':
      return hudStorage.deleteProject(args.project_id);

    case 'hud_manage_group': {
      const liveCtx = await resolveHudLiveContext(args);
      if (liveCtx) return await callLive('hud.manage_group', args);
      if (!args.project_id) throw new Error('project_id required when HUD Studio is not active');
      const rec = hudStorage.getProject(args.project_id);
      const data = { ...newHudProjectData(), ...(rec.data || {}) };
      const groups = Array.isArray(data.groups) ? [...data.groups] : ['Main'];
      if (args.action === 'add' && args.group && !groups.includes(args.group)) {
        groups.push(args.group);
        data.currentGroup = args.group;
      } else if (args.action === 'select' && args.group && groups.includes(args.group)) {
        data.currentGroup = args.group;
      } else if (args.action === 'rename' && args.group && args.new_name) {
        const idx = groups.indexOf(args.group);
        if (idx !== -1) groups[idx] = args.new_name;
        (data.elements || []).forEach((e) => { if (e.group === args.group) e.group = args.new_name; });
        if (data.currentGroup === args.group) data.currentGroup = args.new_name;
      } else if (args.action === 'delete' && args.group && groups.length > 1) {
        data.elements = (data.elements || []).filter((e) => e.group !== args.group);
        const filtered = groups.filter((g) => g !== args.group);
        groups.length = 0;
        groups.push(...filtered);
        if (data.currentGroup === args.group) data.currentGroup = groups[0];
      }
      data.groups = groups;
      hudStorage.updateProject(rec._id, rec.name, data);
      return { groups: data.groups, currentGroup: data.currentGroup };
    }

    case 'hud_add_element': {
      markMutated('hud');
      const liveCtx = await resolveHudLiveContext(args);
      if (liveCtx) return await callLive('hud.add_element', args);
      if (!args.project_id) throw new Error('project_id required when HUD Studio is not active');
      const rec = hudStorage.getProject(args.project_id);
      const data = { ...newHudProjectData(), ...(rec.data || {}) };
      const el = newHudElement(args.type, {
        ...args,
        ...(args.props || {}),
        namespace: data.namespace,
      }, data.elements, args.group || data.currentGroup || 'Main');
      if (el.group && !data.groups.includes(el.group)) data.groups.push(el.group);
      data.elements.push(el);
      hudStorage.updateProject(rec._id, rec.name, data);
      return el;
    }

    case 'hud_update_element': {
      markMutated('hud');
      const liveCtx = await resolveHudLiveContext(args);
      if (liveCtx) return await callLive('hud.update_element', args);
      if (!args.project_id) throw new Error('project_id required when HUD Studio is not active');
      const rec = hudStorage.getProject(args.project_id);
      const data = rec.data;
      const el = (data.elements || []).find((e) => Number(e.id) === Number(args.element_id));
      if (!el) throw new Error(`HUD element not found: ${args.element_id}`);
      const { id: _id, type: _type, ...rest } = args.patch || {};
      Object.assign(el, rest);
      hudStorage.updateProject(rec._id, rec.name, data);
      return el;
    }

    case 'hud_delete_element': {
      markMutated('hud');
      const liveCtx = await resolveHudLiveContext(args);
      if (liveCtx) return await callLive('hud.delete_element', args);
      if (!args.project_id) throw new Error('project_id required when HUD Studio is not active');
      const rec = hudStorage.getProject(args.project_id);
      const data = rec.data;
      const before = (data.elements || []).length;
      data.elements = (data.elements || []).filter((e) => Number(e.id) !== Number(args.element_id));
      if (data.elements.length === before) throw new Error(`HUD element not found: ${args.element_id}`);
      hudStorage.updateProject(rec._id, rec.name, data);
      return { deleted: args.element_id };
    }

    case 'hud_batch_elements': {
      markMutated('hud');
      const liveCtx = await resolveHudLiveContext(args);
      if (liveCtx) {
        const res = await callLive('hud.batch_elements', args);
        let designAudit = null;
        try {
          const snap = await callLive('hud.get_project', { include_images: false });
          const full = auditHudDesign(snap.data || {});
          designAudit = {
            score: full.score,
            grade: full.grade,
            issueCount: full.issues.length,
            topIssues: full.issues.slice(0, 4).map((i) => `[${i.severity}] ${i.msg}${i.fix ? ` -> ${i.fix}` : ''}`),
            nextStep: full.score < 85
              ? 'Fix topIssues, then call studio_capture_preview(overlay: "safezones") to inspect.'
              : 'Call studio_capture_preview(overlay: "safezones") to visually verify.',
          };
        } catch { /* non-fatal */ }
        return designAudit ? { ...res, designAudit } : res;
      }
      if (!args.project_id) throw new Error('project_id required when HUD Studio is not active');
      const rec = hudStorage.getProject(args.project_id);
      const data = { ...newHudProjectData(), ...(rec.data || {}) };
      const results = [];
      for (const item of args.operations || []) {
        const op = item.op || 'add';
        if (op === 'add') {
          const el = newHudElement(item.type, { ...item, ...(item.props || {}), namespace: data.namespace }, data.elements, item.group || data.currentGroup);
          if (el.group && !data.groups.includes(el.group)) data.groups.push(el.group);
          data.elements.push(el);
          results.push({ op: 'add', id: el.id, name: el.name });
        } else if (op === 'update') {
          const el = data.elements.find((e) => Number(e.id) === Number(item.element_id ?? item.id));
          if (el) {
            Object.assign(el, item.patch || {});
            results.push({ op: 'update', id: el.id });
          }
        } else if (op === 'delete') {
          const id = Number(item.element_id ?? item.id);
          data.elements = data.elements.filter((e) => Number(e.id) !== id);
          results.push({ op: 'delete', id });
        }
      }
      hudStorage.updateProject(rec._id, rec.name, data);
      const hudAudit = auditHudDesign(data);
      return {
        count: results.length,
        results,
        designAudit: {
          score: hudAudit.score,
          grade: hudAudit.grade,
          issueCount: hudAudit.issues.length,
          topIssues: hudAudit.issues.slice(0, 4).map((i) => `[${i.severity}] ${i.msg}${i.fix ? ` -> ${i.fix}` : ''}`),
        },
      };
    }

    case 'hud_inspect_budget': {
      const liveCtx = await resolveHudLiveContext(args);
      if (liveCtx) {
        const proj = await callLive('hud.get_project', { include_images: false });
        return inspectHudBudget(proj.data?.elements || []);
      }
      const rec = hudStorage.getProject(args.project_id);
      return inspectHudBudget(rec.data?.elements || []);
    }

    case 'hud_validate': {
      const liveCtx = await resolveHudLiveContext(args);
      const data = liveCtx
        ? ((await callLive('hud.get_project', { include_images: true })).data || {})
        : (hudStorage.getProject(args.project_id).data || {});
      const base = validateHudProject(data);
      const designAudit = auditHudDesign(data);
      const gate = previewGateStatus('hud', !!liveCtx);
      return {
        ...base,
        designAudit,
        previewGate: gate,
      };
    }

    case 'hud_preview_code': {
      const st = await getLiveStatus();
      if (!st.live) throw new Error('hud_preview_code uses the Rust codegen engine and requires KaizerHUD Studio to be running');
      let data;
      if (st.workspace === 'hud' && !args.project_id) {
        data = (await callLive('hud.get_project', { include_images: true })).data;
      } else {
        data = hudStorage.getProject(args.project_id).data;
      }
      return await callLive('rust.hud_preview_code', { data });
    }

    case 'hud_export_pack': {
      const st = await getLiveStatus();
      if (!st.live) throw new Error('hud_export_pack uses the Rust zip/pack builder and requires KaizerHUD Studio to be running');
      let data;
      if (st.workspace === 'hud' && !args.project_id) {
        data = (await callLive('hud.get_project', { include_images: true })).data;
      } else {
        data = hudStorage.getProject(args.project_id).data;
      }
      if (args.mode === 'sync_folder') {
        return await callLive('rust.hud_sync_folder', { data, folder: args.path, force: !!args.force });
      }
      return await callLive('rust.hud_export_zip', { data, outputPath: args.path });
    }

    // ───────── 4. GUI Studio Tools (Live + Offline) ─────────
    case 'list_projects': {
      const items = guiStorage.listProjects().map((item) => {
        try {
          const rec = guiStorage.getProject(item._id);
          const d = normalizeProject(rec.data);
          return { ...item, namespace: d.namespace, menuCount: d.menus.length, imageCount: Object.keys(d.images).length };
        } catch {
          return item;
        }
      });
      return { projectsDir: guiStorage.dir, projects: items };
    }

    case 'get_project': {
      const liveCtx = await resolveGuiLiveContext(args);
      if (liveCtx && (!args.project_id || args.project_id === liveCtx.projectId)) {
        const res = await callLive('gui.get_project', { include_images: !!args.include_images });
        return args.include_images ? res : { ...res, data: stripGuiImages(res.data) };
      }
      const { rec, data } = loadGuiNormalized(args.project_id);
      return {
        _id: rec._id,
        name: rec.name,
        createdAt: rec.createdAt,
        updatedAt: rec.updatedAt,
        data: args.include_images ? data : stripGuiImages(data),
      };
    }

    case 'create_project': {
      const data = newProject(args.namespace || args.name, args.pack_host || 'itemsadder');
      const rec = guiStorage.createProject(args.name, data);
      const st = await getLiveStatus();
      if (st.live && st.workspace === 'gui') {
        await callLive('gui.open_project', { project_id: rec._id });
      }
      return { _id: rec._id, name: rec.name, namespace: data.namespace, menus: data.menus.map((m) => m.id), openedLive: !!(st.live && st.workspace === 'gui') };
    }

    case 'delete_project':
      return guiStorage.deleteProject(args.project_id);

    case 'gui_open_project': {
      const st = await getLiveStatus();
      if (!st.live) throw new Error('KaizerHUD Studio must be open to load a GUI project live');
      if (st.workspace !== 'gui') await callLive('studio.switch_workspace', { workspace: 'gui', force: true });
      return await callLive('gui.open_project', { project_id: args.project_id });
    }

    case 'gui_open_menu': {
      const st = await getLiveStatus();
      if (!st.live || st.workspace !== 'gui') throw new Error('GUI Studio must be active to switch menu page live');
      return await callLive('gui.open_menu', { menu_id: args.menu_id });
    }

    case 'list_menus': {
      const liveCtx = await resolveGuiLiveContext(args);
      const data = liveCtx
        ? normalizeProject((await callLive('gui.get_project', { include_images: false })).data)
        : loadGuiNormalized(args.project_id).data;
      return {
        namespace: data.namespace,
        menus: data.menus.map((m) => ({
          id: m.id, title: m.title, command: m.command, width: m.width, height: m.height,
          prevPage: m.prevPage, nextPage: m.nextPage, elementCount: m.elements.length,
        })),
      };
    }

    case 'get_menu': {
      const liveCtx = await resolveGuiLiveContext(args);
      const data = liveCtx
        ? normalizeProject((await callLive('gui.get_project', { include_images: false })).data)
        : loadGuiNormalized(args.project_id).data;
      return findMenu(data, args.menu_id);
    }

    case 'upsert_menu': {
      markMutated('gui');
      const liveCtx = await resolveGuiLiveContext(args);
      if (liveCtx) return await callLive('gui.upsert_menu', args);
      const { rec, data } = loadGuiNormalized(args.project_id);
      const id = slug(args.menu_id, '');
      if (!id) throw new Error('Invalid menu_id');
      let m = data.menus.find((x) => x.id === id);
      const created = !m;
      if (!m) {
        m = newMenu(id, args.title || id);
        data.menus.push(m);
      }
      if (args.title !== undefined) m.title = String(args.title);
      if (args.command !== undefined) m.command = String(args.command);
      if (args.width !== undefined) m.width = Number(args.width);
      if (args.height !== undefined) m.height = Number(args.height);
      if (args.fullscreen !== undefined) m.fullscreen = !!args.fullscreen;
      if (args.javaMode !== undefined) m.javaMode = args.javaMode === 'mouse' ? 'mouse' : 'hologram';
      if (args.mouseClose !== undefined) m.mouseClose = String(args.mouseClose || 'Close');
      if (args.mouseTitle !== undefined) m.mouseTitle = !!args.mouseTitle;
      if (args.backdrop !== undefined) m.backdrop = String(args.backdrop);
      if (args.backdrop_alpha !== undefined) m.backdropAlpha = Number(args.backdrop_alpha);
      if (args.refresh_ticks !== undefined) m.refreshTicks = Number(args.refresh_ticks);
      if (args.open_sound !== undefined) m.openSound = String(args.open_sound);
      if (args.prev_page !== undefined) m.prevPage = String(args.prev_page);
      if (args.next_page !== undefined) m.nextPage = String(args.next_page);
      const norm = normalizeProject(data);
      guiStorage.updateProject(rec._id, rec.name, norm);
      return { created, menu: findMenu(norm, id) };
    }

    case 'delete_menu': {
      markMutated('gui');
      const liveCtx = await resolveGuiLiveContext(args);
      if (liveCtx) return await callLive('gui.delete_menu', args);
      const { rec, data } = loadGuiNormalized(args.project_id);
      if (data.menus.length <= 1) throw new Error('Cannot delete the only remaining menu in a project');
      const idx = data.menus.findIndex((x) => x.id === args.menu_id);
      if (idx === -1) throw new Error(`Menu not found: ${args.menu_id}`);
      data.menus.splice(idx, 1);
      pruneImages(data);
      guiStorage.updateProject(rec._id, rec.name, data);
      return { deleted: args.menu_id, remainingMenus: data.menus.map((m) => m.id) };
    }

    case 'add_element': {
      markMutated('gui');
      const liveCtx = await resolveGuiLiveContext(args);
      if (liveCtx) return await callLive('gui.add_element', args);
      const { rec, data } = loadGuiNormalized(args.project_id);
      if (!TYPES.includes(args.type)) throw new Error(`Invalid element type: ${args.type}`);
      const m = findMenu(data, args.menu_id);
      const el = newElement(args.type, m);
      if (args.props && typeof args.props === 'object') Object.assign(el, args.props);
      if (args.id !== undefined) el.id = String(args.id);
      if (args.name !== undefined) el.name = String(args.name);
      if (args.x !== undefined) el.x = Number(args.x);
      if (args.y !== undefined) el.y = Number(args.y);
      if (args.w !== undefined) el.w = Number(args.w);
      if (args.h !== undefined) el.h = Number(args.h);
      m.elements.push(el);
      const norm = normalizeProject(data);
      guiStorage.updateProject(rec._id, rec.name, norm);
      const savedMenu = findMenu(norm, m.id);
      return savedMenu.elements[savedMenu.elements.length - 1];
    }

    case 'gui_batch_elements': {
      markMutated('gui');
      const liveCtx = await resolveGuiLiveContext(args);
      if (liveCtx) {
        const res = await callLive('gui.batch_elements', args);
        let designAudit = null;
        try {
          const snap = await callLive('gui.get_project', { include_images: false });
          const norm = normalizeProject(snap.data);
          const m = findMenu(norm, args.menu_id);
          designAudit = compactGuiAudit(m, norm, true);
        } catch { /* non-fatal */ }
        return designAudit ? { ...res, designAudit } : res;
      }
      const { rec, data } = loadGuiNormalized(args.project_id);
      const m = findMenu(data, args.menu_id);
      const out = [];
      for (const item of args.operations || []) {
        const op = item.op || 'add';
        if (op === 'add') {
          const el = newElement(item.type, m);
          if (item.props && typeof item.props === 'object') Object.assign(el, item.props);
          if (item.id !== undefined) el.id = String(item.id);
          if (item.name !== undefined) el.name = String(item.name);
          if (item.x !== undefined) el.x = Number(item.x);
          if (item.y !== undefined) el.y = Number(item.y);
          if (item.w !== undefined) el.w = Number(item.w);
          if (item.h !== undefined) el.h = Number(item.h);
          m.elements.push(el);
          out.push({ op: 'add', id: el.id });
        } else if (op === 'update') {
          const el = m.elements.find((x) => x.id === item.element_id);
          if (el) {
            Object.assign(el, item.patch || {});
            out.push({ op: 'update', id: el.id });
          }
        } else if (op === 'delete') {
          m.elements = m.elements.filter((x) => x.id !== item.element_id);
          out.push({ op: 'delete', id: item.element_id });
        }
      }
      const norm = normalizeProject(data);
      guiStorage.updateProject(rec._id, rec.name, norm);
      const savedMenu = findMenu(norm, m.id);
      return { count: out.length, results: out, designAudit: compactGuiAudit(savedMenu, norm, true) };
    }

    case 'update_element': {
      markMutated('gui');
      const liveCtx = await resolveGuiLiveContext(args);
      if (liveCtx) return await callLive('gui.update_element', args);
      const { rec, data } = loadGuiNormalized(args.project_id);
      const m = findMenu(data, args.menu_id);
      const el = m.elements.find((x) => x.id === args.element_id);
      if (!el) throw new Error(`Element not found: ${args.element_id}`);
      if (args.patch && typeof args.patch === 'object') {
        const { id: _ignoreId, type: _ignoreType, ...rest } = args.patch;
        Object.assign(el, rest);
      }
      const norm = normalizeProject(data);
      guiStorage.updateProject(rec._id, rec.name, norm);
      return findMenu(norm, m.id).elements.find((x) => x.id === el.id);
    }

    case 'delete_element': {
      markMutated('gui');
      const liveCtx = await resolveGuiLiveContext(args);
      if (liveCtx) return await callLive('gui.delete_element', args);
      const { rec, data } = loadGuiNormalized(args.project_id);
      const m = findMenu(data, args.menu_id);
      const idx = m.elements.findIndex((x) => x.id === args.element_id);
      if (idx === -1) throw new Error(`Element not found: ${args.element_id}`);
      m.elements.splice(idx, 1);
      pruneImages(data);
      guiStorage.updateProject(rec._id, rec.name, data);
      return { deleted: args.element_id, menu_id: m.id };
    }

    case 'gui_set_animation': {
      markMutated('gui');
      const liveCtx = await resolveGuiLiveContext(args);
      if (liveCtx) return await callLive('gui.set_animation', args);
      const { rec, data } = loadGuiNormalized(args.project_id);
      const m = findMenu(data, args.menu_id);
      if (args.target === 'menu') {
        m.motion = { ...(m.motion || {}), ...(args.motion || {}) };
      } else {
        const el = m.elements.find((x) => x.id === args.element_id);
        if (!el) throw new Error(`Element not found: ${args.element_id}`);
        el.motion = { ...(el.motion || {}), ...(args.motion || {}) };
      }
      const norm = normalizeProject(data);
      guiStorage.updateProject(rec._id, rec.name, norm);
      return { ok: true, menu_id: m.id, target: args.target };
    }

    case 'link_menus': {
      markMutated('gui');
      const liveCtx = await resolveGuiLiveContext(args);
      if (liveCtx) return await callLive('gui.link_menus', args);
      const { rec, data } = loadGuiNormalized(args.project_id);
      const from = findMenu(data, args.from_menu);
      findMenu(data, args.to_menu);
      if (args.mode === 'next_page') {
        from.nextPage = args.to_menu;
      } else if (args.mode === 'prev_page') {
        from.prevPage = args.to_menu;
      } else if (args.mode === 'button') {
        let btn = args.button_id ? from.elements.find((e) => e.id === args.button_id && e.type === 'button') : null;
        if (!btn && args.create_button === false) throw new Error(`Button not found: ${args.button_id}`);
        if (!btn) {
          btn = newElement('button', from);
          btn.label = args.button_label || args.to_menu;
          if (args.x !== undefined) btn.x = Number(args.x);
          if (args.y !== undefined) btn.y = Number(args.y);
          if (args.w !== undefined) btn.w = Number(args.w);
          if (args.h !== undefined) btn.h = Number(args.h);
          from.elements.push(btn);
        }
        const act = `open:${args.to_menu}`;
        if (!Array.isArray(btn.actions)) btn.actions = [];
        if (!btn.actions.includes(act)) btn.actions.push(act);
      } else {
        throw new Error(`Invalid link mode: ${args.mode}`);
      }
      const norm = normalizeProject(data);
      guiStorage.updateProject(rec._id, rec.name, norm);
      return buildUiFlow(norm);
    }

    case 'gui_group': {
      if (args.action !== 'list') markMutated('gui');
      const liveCtx = await resolveGuiLiveContext(args);
      if (liveCtx) return await callLive('gui.group', args);
      const { rec, data } = loadGuiNormalized(args.project_id);
      const m = findMenu(data, args.menu_id);
      const result = groupOp(m, args);
      if (args.action !== 'list') guiStorage.updateProject(rec._id, rec.name, normalizeProject(data));
      return result;
    }

    case 'gui_review_menu': {
      const liveCtx = await resolveGuiLiveContext(args);
      const data = liveCtx
        ? normalizeProject((await callLive('gui.get_project', { include_images: true })).data)
        : loadGuiNormalized(args.project_id).data;
      const studio = loadStudio();
      if (!studio) throw new Error('GUI Studio scripts were not found, so the review cannot run');
      const p = studio.GS.Model.normalize(JSON.parse(JSON.stringify(data)));
      const menuId = args.menu_id || (liveCtx && (liveCtx.activeMenu || liveCtx.menuId)) || '';
      if (menuId && !p.menus.some((m) => m.id === menuId)) throw new Error(`Menu not found: ${menuId}`);
      const hints = studio.GS.Model.review(p, menuId || undefined);
      const problems = studio.GS.Model.validate(p).filter((x) => !menuId || x.menu === menuId || !x.menu);
      const targetMenus = menuId ? p.menus.filter((m) => m.id === menuId) : p.menus;
      const audits = targetMenus.map((m) => auditGuiMenu(m, p));
      const designAudit = audits.length === 1
        ? audits[0]
        : {
            score: Math.round(audits.reduce((s, a) => s + a.score, 0) / Math.max(1, audits.length)),
            menus: audits,
          };
      const gate = previewGateStatus('gui', !!liveCtx);
      const hasDesignErrors = audits.some((a) => a.issues.some((i) => i.severity === 'error'));
      return {
        menu_id: menuId || '(all pages)',
        ok: !hints.length && !problems.some((x) => x.level === 'error') && !hasDesignErrors,
        hints,
        problems,
        designAudit,
        previewGate: gate,
        next: hints.length || problems.length || (designAudit.score < 85)
          ? 'Fix the listed hints/designAudit issues, run gui_review_menu again, then inspect visually with studio_capture_preview (try overlay: "hitboxes").'
          : (liveCtx ? 'Quality looks strong — confirm final visual polish with studio_capture_preview.' : 'No problems found.'),
      };
    }

    case 'gui_live': {
      const st = await getLiveStatus();
      if (!st.live || st.workspace !== 'gui') throw new Error('KaizerLive Sync needs GUI Studio open (and linked to the server with /kcore link in game, then Live in the toolbar).');
      if (args.action === 'publish' && args.confirm !== true) {
        return { published: false, note: 'Publish changes the live server for every player. Ask the user, then call again with confirm: true.' };
      }
      return await callLive('gui.live', args);
    }

    case 'get_ui_flow': {
      const liveCtx = await resolveGuiLiveContext(args);
      const data = liveCtx
        ? normalizeProject((await callLive('gui.get_project', { include_images: false })).data)
        : loadGuiNormalized(args.project_id).data;
      return buildUiFlow(data);
    }

    case 'generate_panel_image': {
      const art = generateArtPng(args);
      const imgName = `${slug(args.name || `${args.kind || 'panel'}_${args.style || 'rpg'}`, 'art')}.png`;
      const liveCtx = await resolveGuiLiveContext(args);
      if (liveCtx) {
        return await callLive('gui.add_image', { name: imgName, data: art.dataUrl, w: art.w, h: art.h, res: art.detail });
      }
      const { rec, data } = loadGuiNormalized(args.project_id);
      const imageId = addImage(data, { name: imgName, data: art.dataUrl, w: art.w, h: art.h, res: art.detail });
      guiStorage.updateProject(rec._id, rec.name, data);
      return { image_id: imageId, w: art.w, h: art.h, texW: art.texW, texH: art.texH, detail: art.detail };
    }

    case 'add_image_from_file': {
      const absPath = path.resolve(String(args.file_path));
      const buf = fs.readFileSync(absPath);
      const size = readPngSize(buf);
      const detail = [1, 2, 4, 8].includes(Number(args.detail)) ? Number(args.detail) : 1;
      const baseName = args.name || path.basename(absPath);
      const info = {
        name: baseName,
        data: 'data:image/png;base64,' + buf.toString('base64'),
        w: Math.max(1, Math.round(size.w / detail)),
        h: Math.max(1, Math.round(size.h / detail)),
        res: detail,
      };
      const liveCtx = await resolveGuiLiveContext(args);
      if (liveCtx) {
        return await callLive('gui.add_image', info);
      }
      const { rec, data } = loadGuiNormalized(args.project_id);
      const imageId = addImage(data, info);
      guiStorage.updateProject(rec._id, rec.name, data);
      return { image_id: imageId, w: info.w, h: info.h, texW: size.w, texH: size.h, detail };
    }

    case 'validate_project': {
      const liveCtx = await resolveGuiLiveContext(args);
      const data = liveCtx
        ? normalizeProject((await callLive('gui.get_project', { include_images: true })).data)
        : loadGuiNormalized(args.project_id).data;
      const studio = loadStudio();
      const sp = studio ? studio.GS.Model.normalize(JSON.parse(JSON.stringify(data))) : null;
      const baseIssues = studio ? studio.GS.Model.validate(sp) : validateProject(data);
      let bedrockUi = null;
      if (studio && studio.GS.Export && studio.GS.Export.inspectBedrockUi && !baseIssues.some((i) => i.level === 'error')) {
        try {
          bedrockUi = studio.GS.Export.inspectBedrockUi(sp);
        } catch (e) {
          bedrockUi = { valid: false, issues: [{ level: 'error', msg: 'Bedrock server_form check failed: ' + e.message }], totalControls: 0, totalBindings: 0, perMenu: [] };
        }
      }
      const issues = baseIssues.concat(bedrockUi ? bedrockUi.issues : []);
      const errors = issues.filter((i) => i.level === 'error');
      const warnings = issues.filter((i) => i.level !== 'error');
      const hints = studio ? studio.GS.Model.review(sp) : [];
      const flow = buildUiFlow(data);
      const menuAudits = (sp ? sp.menus : data.menus).map((m) => auditGuiMenu(m, sp || data));
      const avgDesignScore = Math.round(menuAudits.reduce((s, a) => s + a.score, 0) / Math.max(1, menuAudits.length));
      const gate = previewGateStatus('gui', !!liveCtx);
      return {
        valid: errors.length === 0,
        errors,
        warnings,
        hints,
        issues,
        designSummary: {
          averageScore: avgDesignScore,
          perMenu: menuAudits.map((a) => ({ menu_id: a.menu_id, score: a.score, grade: a.grade, issueCount: a.issues.length })),
        },
        previewGate: gate,
        bedrockUi: bedrockUi ? {
          valid: bedrockUi.valid,
          totalControls: bedrockUi.totalControls,
          totalBindings: bedrockUi.totalBindings,
          totalBytes: bedrockUi.totalBytes,
          maxLineBytes: bedrockUi.maxLineBytes,
          perMenu: bedrockUi.perMenu,
        } : null,
        flowSummary: { menuCount: flow.nodes.length, edgeCount: flow.edges.length, brokenLinks: flow.brokenLinks, orphanPages: flow.orphanPages },
      };
    }

    case 'export_plugin_yaml': {
      const liveCtx = await resolveGuiLiveContext(args);
      const data = liveCtx
        ? normalizeProject((await callLive('gui.get_project', { include_images: true })).data)
        : loadGuiNormalized(args.project_id).data;
      // GUI Studio's own exporter (same YAML as the app); the old short one only when its scripts are missing
      let exported;
      let exporter = 'studio';
      const full = studioPluginYaml(data);
      if (full) {
        exported = {
          studioYaml: full.studio,
          menus: Object.fromEntries(full.menus.map((m) => [m.id, m.yml])),
          signature: full.signature,
          warnings: full.problems.filter((x) => x.level !== 'error').map((x) => x.msg),
          note: 'Same YAML GUI Studio exports. Pictures (Java/Bedrock packs) are built only by Export inside the app; pack-signature tells KaizerCore which pack these menus need.',
        };
      } else {
        exporter = 'basic';
        exported = exportPluginYaml(data);
        exported.note = 'GUI Studio scripts were not found: basic YAML only (no visibility, roulettes, toggles, tooltips or motion). Export inside GUI Studio for complete files.';
      }
      exported.exporter = exporter;
      exported.previewGate = previewGateStatus('gui', !!liveCtx);
      const writtenFiles = [];
      if (args.out_dir) {
        const outDir = path.resolve(String(args.out_dir));
        const menusDir = path.join(outDir, 'menus');
        fs.mkdirSync(menusDir, { recursive: true });
        const studioPath = path.join(outDir, 'studio.yml');
        fs.writeFileSync(studioPath, exported.studioYaml, 'utf8');
        writtenFiles.push(studioPath);
        for (const [id, yml] of Object.entries(exported.menus)) {
          const mp = path.join(menusDir, `${id}.yml`);
          fs.writeFileSync(mp, yml, 'utf8');
          writtenFiles.push(mp);
        }
      }
      return { ...exported, writtenFiles };
    }

    case 'assets_list_custom': {
      const dir = resolveCustomAssetsDir();
      const catPath = path.join(dir, 'catalog.json');
      if (!fs.existsSync(catPath)) {
        return { sources: [], totalMatched: 0, items: [], catalogDir: dir };
      }
      const cat = JSON.parse(fs.readFileSync(catPath, 'utf8'));
      const q = String(args.query || '').trim().toLowerCase();
      const prov = String(args.provider || '').trim().toLowerCase();
      const kind = String(args.kind || '').trim().toLowerCase();
      const limit = Math.max(1, Math.min(500, Number(args.limit) || 100));
      let items = Array.isArray(cat.items) ? cat.items : [];
      items = items.filter((it) => {
        if (prov && String(it.provider || '').toLowerCase() !== prov) return false;
        if (kind && String(it.kind || '').toLowerCase() !== kind) return false;
        if (q && !String(it.id || '').toLowerCase().includes(q) && !String(it.name || '').toLowerCase().includes(q)) return false;
        return true;
      });
      return {
        sources: Array.isArray(cat.sources) ? cat.sources : [],
        totalMatched: items.length,
        items: items.slice(0, limit).map((it) => ({
          id: it.id,
          provider: it.provider,
          kind: it.kind,
          name: it.name,
          namespace: it.namespace,
          animations: it.animations || [],
          hasModel: !!it.hasModel,
        })),
      };
    }

    // ──────── 5. Dialogue Studio ────────
    case 'dlg_list_projects': {
      const st = await getLiveStatus();
      const out = { projects: dlgStorage.listProjects(), projectsDir: dlgStorage.dir };
      if (st.live && st.workspace === 'dlg') {
        try {
          const cur = await callLive('studio.status', {});
          out.activeProjectId = cur.projectId || null;
        } catch { /* ignore */ }
      }
      return out;
    }

    case 'dlg_get_project': {
      const liveCtx = await resolveDlgLiveContext(args);
      if (liveCtx) {
        const r = await callLive('dlg.get_project', {});
        return { _id: r._id, name: r.name, data: normalizeDlgProject(r.data), source: 'live' };
      }
      const { rec } = loadDlgNormalized(args.project_id);
      return { _id: rec._id, name: rec.name, data: normalizeDlgProject(rec.data), source: 'disk' };
    }

    case 'dlg_create_project': {
      let data;
      let fromExample = null;
      if (args.example_index != null) {
        const ex = loadDlgExamples()[Number(args.example_index)];
        if (!ex) throw new Error(`No example at index ${args.example_index} (see dlg_list_examples)`);
        data = JSON.parse(JSON.stringify(ex.project));
        fromExample = ex.name;
      } else {
        data = newDlgProjectData();
      }
      if (args.name) data.id = String(args.name).trim().replace(/\s+/g, '_').toLowerCase() || data.id;
      const rec = dlgStorage.createProject(data.id, normalizeDlgProject(data));
      let openedLive = false;
      const st = await getLiveStatus();
      if (st.live && args.open_live !== false) {
        try {
          if (st.workspace !== 'dlg') await callLive('studio.switch_workspace', { workspace: 'dlg', force: true });
          await callLive('dlg.open_project', { id: rec._id });
          openedLive = true;
        } catch { /* opening live is best-effort */ }
      }
      markMutated('dlg');
      return { projectId: rec._id, name: rec.name, dialogueId: data.id, pages: data.pages.length, fromExample, openedLive };
    }

    case 'dlg_delete_project':
      return dlgStorage.deleteProject(args.project_id);

    case 'dlg_open_project': {
      const st = await getLiveStatus();
      if (!st.live) throw new Error('KaizerHUD Studio must be open to load a dialogue project live');
      dlgStorage.getProject(args.project_id); // verify it exists first
      if (st.workspace !== 'dlg') await callLive('studio.switch_workspace', { workspace: 'dlg', force: true });
      return await callLive('dlg.open_project', { id: args.project_id });
    }

    case 'dlg_list_examples': {
      return {
        examples: loadDlgExamples().map((e, i) => ({
          index: i,
          name: e.name,
          desc: e.desc,
          features: e.features,
          theme: e.project?.theme,
          pages: e.project?.pages?.length ?? 0,
        })),
      };
    }

    case 'dlg_apply_example': {
      const examples = loadDlgExamples();
      let idx = -1;
      if (args.index != null) idx = Number(args.index);
      else if (args.name) idx = examples.findIndex((e) => String(e.name).toLowerCase() === String(args.name).toLowerCase());
      if (idx < 0 || !examples[idx]) throw new Error('Example not found (pass index or name — see dlg_list_examples)');
      const liveCtx = await resolveDlgLiveContext({});
      if (liveCtx) {
        markMutated('dlg');
        return await callLive('dlg.apply_example', { index: idx });
      }
      const data = JSON.parse(JSON.stringify(examples[idx].project));
      const rec = dlgStorage.createProject(data.id, normalizeDlgProject(data));
      markMutated('dlg');
      return { applied: examples[idx].name, projectId: rec._id, pages: data.pages.length, note: 'Created as a new project on disk (Studio not open on a dialogue).' };
    }

    case 'dlg_set_style': {
      markMutated('dlg');
      const liveCtx = await resolveDlgLiveContext(args);
      if (liveCtx) return await callLive('dlg.set_style', args);
      const { rec, data } = loadDlgNormalized(args.project_id);
      const changed = [];
      if (args.theme) {
        if (!DLG_THEMES.includes(args.theme)) throw new Error(`Unknown theme: ${args.theme} (${DLG_THEMES.join(', ')})`);
        data.theme = args.theme;
        if (!(data.customTextures && data.customTextures.avatar)) data.avatarId = data.theme;
        changed.push(`theme=${data.theme}`);
      }
      if (args.colors && typeof args.colors === 'object') {
        for (const k of ['name', 'dialogue', 'answer', 'selected']) {
          if (args.colors[k]) { data.colors[k] = String(args.colors[k]); changed.push(`color.${k}`); }
        }
      }
      if (args.settings && typeof args.settings === 'object') {
        for (const [k, v] of Object.entries(args.settings)) {
          if (k in data.settings) { data.settings[k] = v; changed.push(`setting.${k}`); }
        }
      }
      if (args.sounds && typeof args.sounds === 'object') {
        for (const k of ['typing', 'selection', 'confirm']) {
          if (args.sounds[k] !== undefined) { data.sounds[k] = String(args.sounds[k]); changed.push(`sound.${k}`); }
        }
      }
      if (args.speaker !== undefined) { data.speaker = String(args.speaker); changed.push('speaker'); }
      if (args.namespace !== undefined) { data.namespace = String(args.namespace); changed.push('namespace'); }
      if (args.dialogue_id !== undefined) { data.id = String(args.dialogue_id); changed.push('id'); }
      dlgStorage.updateProject(rec._id, data.id, data);
      return { changed, projectId: rec._id };
    }

    case 'dlg_manage_page': {
      markMutated('dlg');
      const liveCtx = await resolveDlgLiveContext(args);
      if (liveCtx) {
        return await callLive('dlg.manage_page', {
          action: args.action,
          pageId: args.page_id,
          newId: args.new_id,
          index: args.index,
          page: args.page,
        });
      }
      const { rec, data } = loadDlgNormalized(args.project_id);
      const act = String(args.action || '');
      let result;
      if (act === 'add') {
        const src = args.page || {};
        const id = String(src.id || args.page_id || `page_${data.pages.length + 1}`).trim().replace(/\s+/g, '_');
        if (!id) throw new Error('page id is required');
        if (data.pages.some((p) => p.id === id)) throw new Error(`Page id already exists: ${id}`);
        const page = { id, speaker: '', lines: ['...'], goto: '', preActions: [], postActions: [], exitActions: [], answers: [] };
        applyPageFields(page, src);
        const at = Number.isInteger(args.index) ? Math.max(0, Math.min(data.pages.length, args.index)) : data.pages.length;
        data.pages.splice(at, 0, page);
        result = { added: id, index: at };
      } else if (act === 'update') {
        const page = findDlgPage(data, String(args.page_id || ''));
        applyPageFields(page, args.page || {});
        result = { updated: page.id };
      } else if (act === 'delete') {
        const id = String(args.page_id || '');
        if (data.pages.length <= 1) throw new Error('A dialogue needs at least 1 page');
        const idx = data.pages.findIndex((p) => p.id === id);
        if (idx < 0) throw new Error(`Page not found: ${id}`);
        data.pages.splice(idx, 1);
        fixRenamedRefs(data, id, '');
        result = { deleted: id };
      } else if (act === 'rename') {
        const page = findDlgPage(data, String(args.page_id || ''));
        const newId = String(args.new_id || '').trim().replace(/\s+/g, '_');
        if (!newId) throw new Error('new_id is required');
        if (data.pages.some((p) => p !== page && p.id === newId)) throw new Error(`Page id already exists: ${newId}`);
        const oldId = page.id;
        page.id = newId;
        fixRenamedRefs(data, oldId, newId);
        result = { renamed: oldId, to: newId };
      } else if (act === 'reorder') {
        const id = String(args.page_id || '');
        const from = data.pages.findIndex((p) => p.id === id);
        if (from < 0) throw new Error(`Page not found: ${id}`);
        const to = Math.max(0, Math.min(data.pages.length - 1, Number(args.index)));
        const [pg] = data.pages.splice(from, 1);
        data.pages.splice(to, 0, pg);
        result = { moved: id, index: to };
      } else {
        throw new Error(`Unknown page action: ${act} (add/update/delete/rename/reorder)`);
      }
      dlgStorage.updateProject(rec._id, rec.name, data);
      return { ...result, projectId: rec._id };
    }

    case 'dlg_manage_answer': {
      markMutated('dlg');
      const liveCtx = await resolveDlgLiveContext(args);
      if (liveCtx) {
        return await callLive('dlg.manage_answer', {
          action: args.action,
          pageId: args.page_id,
          answerId: args.answer_id,
          answerIndex: args.answer_index,
          answer: args.answer,
        });
      }
      const { rec, data } = loadDlgNormalized(args.project_id);
      const page = findDlgPage(data, String(args.page_id || ''));
      page.answers = Array.isArray(page.answers) ? page.answers : [];
      page.goto = '';
      const act = String(args.action || '');
      const locate = () => {
        if (args.answer_id != null) {
          const i = page.answers.findIndex((a) => String(a.id) === String(args.answer_id));
          if (i >= 0) return i;
        }
        if (Number.isInteger(args.answer_index)) {
          if (args.answer_index >= 0 && args.answer_index < page.answers.length) return args.answer_index;
        }
        throw new Error('Answer not found (pass answer_id or answer_index)');
      };
      let result;
      if (act === 'add') {
        const a = normAnswer(args.answer || {}, page.answers.length);
        page.answers.push(a);
        result = { added: a.id, page: page.id, count: page.answers.length };
      } else if (act === 'update') {
        const i = locate();
        const cur = page.answers[i];
        const src = args.answer || {};
        page.answers[i] = normAnswer({
          ...cur, ...src,
          reply: src.reply !== undefined ? src.reply : cur.reply,
          actions: src.actions !== undefined ? src.actions : cur.actions,
        }, i);
        result = { updated: page.answers[i].id, page: page.id };
      } else if (act === 'delete') {
        const i = locate();
        const [gone] = page.answers.splice(i, 1);
        result = { deleted: gone.id, page: page.id, count: page.answers.length };
      } else {
        throw new Error(`Unknown answer action: ${act} (add/update/delete)`);
      }
      dlgStorage.updateProject(rec._id, rec.name, data);
      return { ...result, projectId: rec._id };
    }

    case 'dlg_link_pages': {
      markMutated('dlg');
      const liveCtx = await resolveDlgLiveContext(args);
      if (liveCtx) {
        return await callLive('dlg.link_pages', {
          from: args.from,
          to: args.to,
          mode: args.mode,
          choiceIndex: args.choice_index,
          choiceLabel: args.choice_label,
        });
      }
      const { rec, data } = loadDlgNormalized(args.project_id);
      const from = findDlgPage(data, String(args.from || ''));
      findDlgPage(data, String(args.to || ''));
      const to = String(args.to);
      const mode = String(args.mode || 'goto');
      let result;
      if (mode === 'goto') {
        from.answers = [];
        from.goto = to;
        result = { from: from.id, to, mode };
      } else if (mode === 'choice') {
        from.goto = '';
        let idx = Number.isInteger(args.choice_index) ? args.choice_index : -1;
        if (idx < 0 || idx >= from.answers.length) {
          from.answers.push(normAnswer({ text: args.choice_label || to }, from.answers.length));
          idx = from.answers.length - 1;
        }
        from.answers[idx].goto = to;
        result = { from: from.id, to, mode, choiceIndex: idx };
      } else {
        throw new Error('mode must be goto or choice');
      }
      dlgStorage.updateProject(rec._id, rec.name, data);
      return { ...result, projectId: rec._id };
    }

    case 'dlg_validate': {
      const liveCtx = await resolveDlgLiveContext(args);
      const data = liveCtx
        ? normalizeDlgProject((await callLive('dlg.get_project', {})).data)
        : loadDlgNormalized(args.project_id).data;
      const report = validateDlgProject(data);
      report.previewGate = previewGateStatus('dlg', !!liveCtx);
      return report;
    }

    case 'dlg_export': {
      const st = await getLiveStatus();
      if (!st.live) throw new Error('dlg_export requires the running desktop app (Rust codegen) — open KaizerHUD Studio first');
      const liveCtx = await resolveDlgLiveContext(args);
      const data = liveCtx
        ? normalizeDlgProject((await callLive('dlg.get_project', {})).data)
        : loadDlgNormalized(args.project_id).data;
      const report = validateDlgProject(data);
      if (report.errors.length) {
        throw new Error(`Fix these first: ${report.errors.join(' | ')}`);
      }
      const ns = data.namespace || 'kzdlg';
      const payload = {
        namespace: ns,
        geyserPlatform: args.geyser_platform || data.geyserPlatform || 'spigot',
        fileName: `KaizerDialogue_${data.id || 'dialogue'}.zip`,
        packHost: args.pack_host || data.packHost || 'craftengine',
        project: data,
      };
      const r = await callLive('rust.dlg_export_bundle', { payload, outputPath: args.output_path }, 60000);
      return { ...r, dialogueId: data.id, namespace: ns, warnings: report.warnings };
    }

    default:
      throw Object.assign(new Error(`Unknown tool: ${name}`), { code: -32601 });
  }
}

function writeMsg(obj) {
  process.stdout.write(JSON.stringify(obj) + '\n');
}

function sendResult(id, result) {
  writeMsg({ jsonrpc: '2.0', id, result });
}

function sendError(id, code, message) {
  writeMsg({ jsonrpc: '2.0', id, error: { code, message } });
}

async function handleMessage(msg) {
  if (!msg || typeof msg !== 'object') return;
  const { id, method, params } = msg;
  const hasId = id !== undefined && id !== null;

  // the client answering a request of ours (elicitation/create)
  if (!method && hasId && serverPending.has(id)) {
    const p = serverPending.get(id);
    serverPending.delete(id);
    if (msg.error) p.reject(new Error(msg.error.message || 'client error'));
    else p.resolve(msg.result);
    return;
  }

  if (method === 'notifications/initialized' || method === 'notifications/cancelled') {
    return;
  }
  if (!hasId) return;

  try {
    if (method === 'initialize') {
      const reqVer = params?.protocolVersion;
      const protocolVersion = SUPPORTED_PROTOCOLS.includes(reqVer) ? reqVer : '2024-11-05';
      clientState.capabilities = params?.capabilities || {};
      clientState.protocolVersion = protocolVersion;
      clientState.name = params?.clientInfo?.name || '';
      return sendResult(id, {
        protocolVersion,
        capabilities: {
          tools: { listChanged: false },
          resources: { subscribe: false, listChanged: false },
          prompts: { listChanged: false },
        },
        serverInfo: SERVER_INFO,
        instructions: SERVER_INSTRUCTIONS,
      });
    }

    if (method === 'ping') {
      return sendResult(id, {});
    }

    if (method === 'prompts/list') {
      return sendResult(id, { prompts: PROMPTS });
    }

    if (method === 'prompts/get') {
      const p = PROMPTS.find((x) => x.name === params?.name);
      if (!p) return sendError(id, -32602, `Unknown prompt: ${params?.name}`);
      return sendResult(id, {
        description: p.description,
        messages: [{ role: 'user', content: { type: 'text', text: promptMessages(p.name, params?.arguments) } }],
      });
    }

    if (method === 'tools/list') {
      return sendResult(id, { tools: TOOLS });
    }

    if (method === 'tools/call') {
      const toolName = params?.name;
      const toolArgs = params?.arguments || {};
      try {
        const result = await handleToolCall(toolName, toolArgs);
        if (result && Array.isArray(result._mcpContent)) {
          return sendResult(id, { content: result._mcpContent, isError: false });
        }
        return sendResult(id, {
          content: [{ type: 'text', text: JSON.stringify(result, null, 2) }],
          isError: false,
        });
      } catch (err) {
        if (err.code === -32601) return sendError(id, -32601, err.message);
        return sendResult(id, {
          content: [{ type: 'text', text: String(err?.message || err) }],
          isError: true,
        });
      }
    }

    if (method === 'resources/list') {
      return sendResult(id, {
        resources: [
          {
            uri: 'kaizer://docs/schema',
            name: 'KaizerHUD Studio Schema (HUD + GUI)',
            description: 'Live Bridge, HUD elements, GUI menus, actions, and storage locations',
            mimeType: 'text/markdown',
          },
          {
            uri: 'kaizer://docs/design_system',
            name: 'KaizerHUD Studio Creative Design Guide',
            description: 'Bedrock 480x270 canvas rules, safe zones, and bespoke aesthetic recipes',
            mimeType: 'text/markdown',
          },
          {
            uri: 'kaizer://projects',
            name: 'Local HUD & GUI Projects',
            description: 'Live JSON listing of both HUD (projects/) and GUI (gui_projects/) projects',
            mimeType: 'application/json',
          },
        ],
      });
    }

    if (method === 'resources/read') {
      const uri = params?.uri;
      if (uri === 'kaizer://docs/schema') {
        return sendResult(id, { contents: [{ uri, mimeType: 'text/markdown', text: SCHEMA_DOC }] });
      }
      if (uri === 'kaizer://docs/design_system') {
        return sendResult(id, { contents: [{ uri, mimeType: 'text/markdown', text: DESIGN_SYSTEM_DOC }] });
      }
      if (uri === 'kaizer://projects') {
        return sendResult(id, {
          contents: [{
            uri,
            mimeType: 'application/json',
            text: JSON.stringify({
              hudProjects: hudStorage.listProjects(),
              guiProjects: guiStorage.listProjects(),
            }, null, 2),
          }],
        });
      }
      return sendError(id, -32602, `Unknown resource URI: ${uri}`);
    }

    return sendError(id, -32601, `Method not found: ${method}`);
  } catch (err) {
    return sendError(id, -32603, String(err?.message || err));
  }
}

const rl = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
rl.on('line', (line) => {
  const trimmed = line.trim();
  if (!trimmed) return;
  Promise.resolve().then(() => handleMessage(JSON.parse(trimmed))).catch((err) => {
    console.error('[kaizer-studio-mcp] invalid JSON line:', err.message);
  });
});
