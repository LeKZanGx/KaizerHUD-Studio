/**
 * Quantitative Design Critique & WCAG Contrast Engine for KaizerHUD Studio MCP.
 * Audits GUI menus (Java hologram + Bedrock form) and HUD layouts (480x270) for:
 *  - WCAG 2.1 contrast ratios (supporting hex + Minecraft &/§ color codes)
 *  - Typography hierarchy & visual balance
 *  - Hitbox minimums & interactive element overlap detection
 *  - Row/column spacing & alignment consistency
 *  - Polish signals (hover states, custom textures, open motion, exit path)
 *  - HUD safe-zone collisions (vanilla hotbar/EXP & Bedrock mobile top touch bar)
 */

const MC_COLORS = {
  '0': '#000000',
  '1': '#0000aa',
  '2': '#00aa00',
  '3': '#00aaaa',
  '4': '#aa0000',
  '5': '#aa00aa',
  '6': '#ffaa00',
  '7': '#aaaaaa',
  '8': '#555555',
  '9': '#5555ff',
  a: '#55ff55',
  b: '#55ffff',
  c: '#ff5555',
  d: '#ff55ff',
  e: '#ffff55',
  f: '#ffffff',
};

const ANCHORS = {
  top_left: { x: 0, y: 0 },
  top_middle: { x: 0.5, y: 0 },
  top_right: { x: 1, y: 0 },
  middle_left: { x: 0, y: 0.5 },
  left_middle: { x: 0, y: 0.5 },
  center: { x: 0.5, y: 0.5 },
  middle_right: { x: 1, y: 0.5 },
  right_middle: { x: 1, y: 0.5 },
  bottom_left: { x: 0, y: 1 },
  bottom_middle: { x: 0.5, y: 1 },
  bottom_right: { x: 1, y: 1 },
};

export function parseCssColor(input, fallback = null) {
  if (input == null || input === '' || input === 'transparent' || input === 'none') return fallback;
  if (Array.isArray(input) && input.length >= 3) {
    const mult = input.some((v) => Number(v) > 1) ? 1 : 255;
    return [
      Math.max(0, Math.min(255, Math.round(Number(input[0]) * mult))),
      Math.max(0, Math.min(255, Math.round(Number(input[1]) * mult))),
      Math.max(0, Math.min(255, Math.round(Number(input[2]) * mult))),
      input.length >= 4 ? Math.max(0, Math.min(1, Number(input[3]) > 1 ? Number(input[3]) / 255 : Number(input[3]))) : 1,
    ];
  }
  const s = String(input).trim();
  const rgba = /^rgba?\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)(?:\s*,\s*([\d.]+))?\s*\)$/i.exec(s);
  if (rgba) {
    return [
      Math.max(0, Math.min(255, Math.round(Number(rgba[1])))),
      Math.max(0, Math.min(255, Math.round(Number(rgba[2])))),
      Math.max(0, Math.min(255, Math.round(Number(rgba[3])))),
      rgba[4] != null ? Math.max(0, Math.min(1, Number(rgba[4]))) : 1,
    ];
  }
  const h = s.startsWith('#') ? s.slice(1) : s;
  if (/^[0-9a-f]{3}$/i.test(h)) {
    return [parseInt(h[0] + h[0], 16), parseInt(h[1] + h[1], 16), parseInt(h[2] + h[2], 16), 1];
  }
  if (/^[0-9a-f]{6}$/i.test(h)) {
    const v = parseInt(h, 16);
    return [(v >> 16) & 255, (v >> 8) & 255, v & 255, 1];
  }
  if (/^[0-9a-f]{8}$/i.test(h)) {
    return [
      parseInt(h.slice(0, 2), 16),
      parseInt(h.slice(2, 4), 16),
      parseInt(h.slice(4, 6), 16),
      parseInt(h.slice(6, 8), 16) / 255,
    ];
  }
  return fallback;
}

function relativeLuminance(rgb) {
  const lin = (c) => {
    const v = c / 255;
    return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
  };
  return 0.2126 * lin(rgb[0]) + 0.7152 * lin(rgb[1]) + 0.0722 * lin(rgb[2]);
}

function compositeOver(fg, bg) {
  const a = fg[3] != null ? fg[3] : 1;
  return [
    Math.round(fg[0] * a + bg[0] * (1 - a)),
    Math.round(fg[1] * a + bg[1] * (1 - a)),
    Math.round(fg[2] * a + bg[2] * (1 - a)),
    1,
  ];
}

export function contrastRatio(fgInput, bgInput) {
  const bgBase = [20, 23, 32, 1];
  const bgRaw = parseCssColor(bgInput, bgBase);
  const bg = compositeOver(bgRaw, bgBase);
  const fgRaw = parseCssColor(fgInput, [255, 255, 255, 1]);
  const fg = compositeOver(fgRaw, bg);
  const l1 = relativeLuminance(fg);
  const l2 = relativeLuminance(bg);
  const hi = Math.max(l1, l2);
  const lo = Math.min(l1, l2);
  return Math.round(((hi + 0.05) / (lo + 0.05)) * 100) / 100;
}

function extractLeadingTextColor(rawText, fallbackHex) {
  const s = String(rawText || '').trim();
  const hexMatch = /^(?:&#|§#|#)([0-9a-f]{6})/i.exec(s);
  if (hexMatch) return '#' + hexMatch[1];
  const miniMatch = /^<#([0-9a-f]{6})>/i.exec(s);
  if (miniMatch) return '#' + miniMatch[1];
  const mcMatch = /^(?:[&§]([0-9a-f]))/i.exec(s);
  if (mcMatch) return MC_COLORS[mcMatch[1].toLowerCase()] || fallbackHex;
  return fallbackHex || '#ffffff';
}

function rectOverlapArea(a, b) {
  const ox = Math.max(0, Math.min(a.x + a.w, b.x + b.w) - Math.max(a.x, b.x));
  const oy = Math.max(0, Math.min(a.y + a.h, b.y + b.h) - Math.max(a.y, b.y));
  return ox * oy;
}

function boxesIntersect(a, b, pad = 0) {
  return (
    a.x + pad < b.x + b.w - pad &&
    a.x + a.w - pad > b.x + pad &&
    a.y + pad < b.y + b.h - pad &&
    a.y + a.h - pad > b.y + pad
  );
}

function gradeFromScore(score) {
  if (score >= 92) return 'S';
  if (score >= 82) return 'A';
  if (score >= 70) return 'B';
  if (score >= 55) return 'C';
  return 'D';
}

function detectSpacingIssues(elements, menuId, issues) {
  const interactives = elements.filter((e) => !e.hidden && (e.type === 'button' || e.type === 'input'));
  if (interactives.length < 3) return;

  // Group into horizontal rows (similar y & height within 6px)
  const used = new Set();
  for (let i = 0; i < interactives.length; i++) {
    if (used.has(interactives[i].id)) continue;
    const base = interactives[i];
    const row = interactives.filter(
      (e) => Math.abs((e.y || 0) - (base.y || 0)) <= 6 && Math.abs((e.h || 0) - (base.h || 0)) <= 6,
    );
    if (row.length >= 3) {
      row.forEach((e) => used.add(e.id));
      row.sort((a, b) => (a.x || 0) - (b.x || 0));

      // Check subtle y-jitter (1..5px off alignment)
      const ys = row.map((e) => Math.round(e.y || 0));
      const ySpread = Math.max(...ys) - Math.min(...ys);
      if (ySpread >= 1 && ySpread <= 5) {
        issues.push({
          severity: 'warn',
          category: 'alignment',
          menu: menuId,
          elements: row.map((e) => e.id),
          msg: `Row of ${row.length} controls is misaligned vertically by ${ySpread}px.`,
          fix: 'Run studio_layout_helper with op="align_top" on these element_ids.',
        });
      }

      // Check inconsistent horizontal gaps
      const gaps = [];
      for (let k = 0; k < row.length - 1; k++) {
        gaps.push(Math.round((row[k + 1].x || 0) - ((row[k].x || 0) + (row[k].w || 0))));
      }
      if (gaps.every((g) => g >= 0)) {
        const spread = Math.max(...gaps) - Math.min(...gaps);
        if (spread >= 4) {
          issues.push({
            severity: 'warn',
            category: 'spacing',
            menu: menuId,
            elements: row.map((e) => e.id),
            msg: `Uneven horizontal gaps in row (${gaps.join('px, ')}px).`,
            fix: 'Run studio_layout_helper with op="distribute_h" (or consistent 8px/12px gap).',
          });
        }
      }
    }
  }
}

/**
 * Audit a single GUI menu for visual design quality, accessibility, and polish.
 */
export function auditGuiMenu(menu, project = null) {
  const issues = [];
  const elements = Array.isArray(menu?.elements) ? menu.elements.filter((e) => !e.hidden) : [];
  const W = Math.max(1, Number(menu?.width) || 320);
  const H = Math.max(1, Number(menu?.height) || 200);
  const menuId = menu?.id || 'menu';
  const defaultBg = menu?.fullscreen ? (menu.backdrop || '#0d1018') : '#141720';

  if (elements.length === 0) {
    return {
      menu_id: menuId,
      score: 20,
      grade: 'D',
      elementCount: 0,
      issues: [{
        severity: 'error',
        category: 'layout',
        menu: menuId,
        msg: 'Menu has no visible elements.',
        fix: 'Add a background panel, title, content elements, and a close/back button.',
      }],
      metrics: { buttons: 0, hoverCoverage: 0, texturedButtons: 0, contrastChecks: 0, overlaps: 0 },
    };
  }

  let penalty = 0;
  const addIssue = (item, pts) => {
    issues.push({ menu: menuId, ...item });
    penalty += pts;
  };

  // 1. Out-of-bounds & tight edge crowding (ignore full-bleed backdrop images)
  let edgeCramped = 0;
  for (const el of elements) {
    const x = Number(el.x) || 0;
    const y = Number(el.y) || 0;
    const w = Math.max(1, Number(el.w) || 1);
    const h = Math.max(1, Number(el.h) || 1);
    const isFullBg = el.type === 'image' && w >= W * 0.85 && h >= H * 0.85;
    if (x < -1 || y < -1 || x + w > W + 1 || y + h > H + 1) {
      addIssue({
        severity: 'error',
        category: 'bounds',
        element: el.id,
        msg: `"${el.name || el.id}" (${x},${y} ${w}x${h}) extends outside ${W}x${H} canvas.`,
        fix: 'Move or resize inside canvas bounds with at least 8px outer margin.',
      }, 10);
    } else if (!isFullBg && el.type !== 'scroll_area' && (x < 4 || y < 4 || W - (x + w) < 4 || H - (y + h) < 4)) {
      edgeCramped++;
    }
  }
  if (edgeCramped >= 2) {
    addIssue({
      severity: 'polish',
      category: 'spacing',
      msg: `${edgeCramped} elements sit <4px from the canvas edge (cramped framing).`,
      fix: 'Leave 8-16px breathing margin inside the outer panel border.',
    }, 4);
  }

  // 2. Interactive hitbox overlaps & minimum touch/cursor target size
  const interactives = elements.filter((e) => e.type === 'button' || e.type === 'input');
  let overlapCount = 0;
  for (let i = 0; i < interactives.length; i++) {
    const a = interactives[i];
    const aw = Number(a.w) || 0;
    const ah = Number(a.h) || 0;
    if (aw < 22 || ah < 14) {
      addIssue({
        severity: 'warn',
        category: 'hitbox',
        element: a.id,
        msg: `Interactive "${a.name || a.id}" is very small (${aw}x${ah}px) — hard to click in 3D or tap on mobile.`,
        fix: 'Use at least 28x18px (ideal 36x22px+ for primary buttons).',
      }, 5);
    }
    for (let j = i + 1; j < interactives.length; j++) {
      const b = interactives[j];
      // Skip overlap check if they are in different mutually-exclusive visibility groups
      if (a.group && b.group && a.group !== b.group) continue;
      if (boxesIntersect(a, b, 1)) {
        overlapCount++;
        addIssue({
          severity: 'error',
          category: 'overlap',
          elements: [a.id, b.id],
          msg: `Interactive controls "${a.name || a.id}" and "${b.name || b.id}" overlap — clicks will collide.`,
          fix: 'Separate their x/y coordinates or run studio_layout_helper.',
        }, 12);
      }
    }
  }

  // 3. WCAG Contrast audit for text, buttons, inputs
  let contrastChecks = 0;
  let contrastFails = 0;
  for (const el of elements) {
    if (el.type === 'text' && String(el.text || '').trim()) {
      contrastChecks++;
      const fg = extractLeadingTextColor(el.text, el.color || '#ffffff');
      const bg = el.bgColor && el.bgColor !== 'transparent' ? el.bgColor : defaultBg;
      const ratio = contrastRatio(fg, bg);
      const minRatio = (Number(el.scale) || 1) >= 1.5 ? 3.0 : 4.5;
      if (ratio < minRatio) {
        contrastFails++;
        if (contrastFails <= 3) {
          addIssue({
            severity: 'warn',
            category: 'contrast',
            element: el.id,
            msg: `Low text contrast (${ratio}:1, min ${minRatio}:1) on "${el.name || el.id}" (${fg} on ${bg}).`,
            fix: 'Use brighter text (#f8fafc / #ffe082) or add a darker panel behind it.',
          }, 6);
        }
      }
    } else if (el.type === 'button' && String(el.label || '').trim()) {
      contrastChecks++;
      const fg = extractLeadingTextColor(el.label, el.labelColor || '#ffffff');
      const bg = el.image ? '#1d2433' : '#2c3d59';
      const ratio = contrastRatio(fg, bg);
      if (ratio < 3.5) {
        contrastFails++;
        if (contrastFails <= 3) {
          addIssue({
            severity: 'warn',
            category: 'contrast',
            element: el.id,
            msg: `Low button label contrast (${ratio}:1) on "${el.name || el.id}".`,
            fix: 'Set labelColor to high-contrast #ffffff or #fff6d6 with labelShadow: true.',
          }, 5);
        }
      }
    }
  }

  // 4. Typography hierarchy
  const textEls = elements.filter((e) => e.type === 'text' && String(e.text || '').trim());
  if (textEls.length >= 3) {
    const scales = textEls.map((e) => Math.round((Number(e.scale) || 1) * 10) / 10);
    const maxScale = Math.max(...scales);
    const minScale = Math.min(...scales);
    if (maxScale - minScale < 0.25) {
      addIssue({
        severity: 'polish',
        category: 'typography',
        msg: `Flat typography hierarchy: all ${textEls.length} text layers share scale ~${maxScale}.`,
        fix: 'Make the page title larger (scale 1.5-2.0) and subtitles/captions smaller (0.8-1.0).',
      }, 5);
    }
  }

  // 5. Spacing & alignment consistency
  detectSpacingIssues(elements, menuId, issues);
  const spacingWarns = issues.filter((i) => i.category === 'alignment' || i.category === 'spacing').length;
  penalty += Math.min(12, spacingWarns * 4);

  // 6. Polish: custom button art, hover feedback, exit path, menu motion
  const buttons = elements.filter((e) => e.type === 'button');
  const texturedButtons = buttons.filter((b) => !!b.image).length;
  const hoverButtons = buttons.filter(
    (b) => !!b.hoverImage || (Number(b.hoverScale) && Number(b.hoverScale) !== 1) || !!b.hoverSound || (b.motion && b.motion.hover),
  ).length;

  if (buttons.length >= 2 && texturedButtons === 0) {
    addIssue({
      severity: 'warn',
      category: 'polish',
      msg: `All ${buttons.length} buttons use plain fallback boxes with no custom texture.`,
      fix: 'Call art_generate_ui_kit (with attach_to_project: true) or art_render_svg to assign matching normal + hover button art.',
    }, 10);
  } else if (buttons.length >= 2 && hoverButtons === 0) {
    addIssue({
      severity: 'polish',
      category: 'polish',
      msg: `None of the ${buttons.length} buttons have hover feedback (hoverImage / hoverScale / hoverSound).`,
      fix: 'Assign hoverImage from art_generate_ui_kit or set hoverScale: 1.05 + hoverSound for tactile feel.',
    }, 6);
  }

  const hasExit = buttons.some((b) =>
    Array.isArray(b.actions) && b.actions.some((a) => /^(close|back|open:|prev|next)/i.test(String(a).trim())),
  ) || !!menu?.prevPage || !!menu?.nextPage;
  if (!hasExit && buttons.length > 0) {
    addIssue({
      severity: 'warn',
      category: 'navigation',
      msg: 'No Back / Close / navigation action found on any button.',
      fix: 'Add a clearly placed Close or Back button (actions: ["close"] or ["back"]).',
    }, 8);
  }

  const hasBg = elements.some((e) => e.type === 'image' && (Number(e.w) || 0) >= W * 0.5 && (Number(e.h) || 0) >= H * 0.5);
  if (!hasBg && !menu?.fullscreen) {
    addIssue({
      severity: 'polish',
      category: 'visual',
      msg: 'Menu has no background panel/frame image.',
      fix: 'Generate a cohesive frame with art_generate_ui_kit or art_render_svg at layer 0.',
    }, 6);
  }

  const hasMotion = !!(menu?.motion && menu.motion.preset && menu.motion.preset !== 'none');
  if (!hasMotion) {
    addIssue({
      severity: 'polish',
      category: 'motion',
      msg: 'Menu has no entrance animation.',
      fix: 'Optionally call gui_set_animation (target: "menu", preset: "fade" or "pop") for smooth feel.',
    }, 3);
  }

  // Multi-page consistency check if project is passed
  if (project && Array.isArray(project.menus) && project.menus.length >= 2) {
    const dims = new Set(project.menus.map((m) => `${m.width}x${m.height}`));
    if (dims.size > 2) {
      addIssue({
        severity: 'polish',
        category: 'consistency',
        msg: `Project uses ${dims.size} different menu canvas sizes (${[...dims].join(', ')}).`,
        fix: 'Standardize sibling pages to 1-2 consistent canvas dimensions (e.g. 320x200 main, 220x130 modal).',
      }, 3);
    }
  }

  const score = Math.max(0, Math.min(100, 100 - penalty));
  const grade = gradeFromScore(score);
  return {
    menu_id: menuId,
    score,
    grade,
    elementCount: elements.length,
    issues,
    metrics: {
      buttons: buttons.length,
      texturedButtons,
      hoverCoverage: buttons.length ? Math.round((hoverButtons / buttons.length) * 100) : 100,
      contrastChecks,
      overlaps: overlapCount,
    },
  };
}

/**
 * Compact inline audit suitable for attaching to batch/mutation tool responses
 * without overwhelming context tokens.
 */
export function compactGuiAudit(menu, project = null, previewPending = true) {
  const full = auditGuiMenu(menu, project);
  const topIssues = full.issues
    .slice()
    .sort((a, b) => {
      const rank = { error: 0, warn: 1, polish: 2 };
      return (rank[a.severity] ?? 3) - (rank[b.severity] ?? 3);
    })
    .slice(0, 4)
    .map((i) => `[${i.severity}] ${i.msg}${i.fix ? ` -> ${i.fix}` : ''}`);
  return {
    score: full.score,
    grade: full.grade,
    issueCount: full.issues.length,
    topIssues,
    nextStep: full.score < 85
      ? 'Fix the topIssues above, then call studio_capture_preview (try overlay: "hitboxes" or "safezones") to inspect visually.'
      : (previewPending
        ? 'Design score looks solid — call studio_capture_preview to visually confirm layout and contrast before finishing.'
        : 'Design looks clean and visually verified.'),
  };
}

/**
 * Audit a HUD project (480x270 Bedrock virtual canvas) for safe zones, layering, and contrast.
 */
export function auditHudDesign(hudData) {
  const W = 480;
  const H = 270;
  const curGroup = hudData?.currentGroup || 'Main';
  const elements = (Array.isArray(hudData?.elements) ? hudData.elements : [])
    .filter((e) => !e.hidden && (e.group || 'Main') === curGroup);
  const hasCustomWidgets = !!hudData?.widgetsImageData;
  const issues = [];
  let penalty = 0;

  const resolveBox = (el) => {
    const sz = Array.isArray(el.size) ? el.size : [32, 16];
    const off = Array.isArray(el.offset) ? el.offset : [0, 0];
    const af = ANCHORS[el.anchor_from] || ANCHORS.top_left;
    const at = ANCHORS[el.anchor_to || el.anchor_from] || ANCHORS.top_left;
    return {
      x: af.x * W - at.x * sz[0] + (Number(off[0]) || 0),
      y: af.y * H - at.y * sz[1] + (Number(off[1]) || 0),
      w: Math.max(1, Number(sz[0]) || 1),
      h: Math.max(1, Number(sz[1]) || 1),
    };
  };

  const hotbarZone = { x: 140, y: 220, w: 200, h: 50 };
  const mobileTopZone = { x: 180, y: 0, w: 120, h: 24 };
  const boxes = elements.map((el) => ({ el, box: resolveBox(el), layer: Number(el.layer) || 100 }));

  for (const { el, box, layer } of boxes) {
    // 1. Out of 480x270 screen
    if (box.x < -2 || box.y < -2 || box.x + box.w > W + 2 || box.y + box.h > H + 2) {
      issues.push({
        severity: 'error',
        category: 'bounds',
        element: el.id,
        msg: `HUD element "${el.name || el.id}" goes off 480x270 screen (${Math.round(box.x)},${Math.round(box.y)} ${Math.round(box.w)}x${Math.round(box.h)}).`,
        fix: 'Adjust anchor_from/anchor_to or offset so it stays within 480x270.',
      });
      penalty += 10;
    }

    // 2. Vanilla Hotbar / EXP collision
    if (!hasCustomWidgets && el.barType !== 'exp' && boxesIntersect(box, hotbarZone, 1)) {
      issues.push({
        severity: 'warn',
        category: 'safezone',
        element: el.id,
        msg: `"${el.name || el.id}" overlaps vanilla hotbar/EXP zone (x=140..340, y=220..270).`,
        fix: 'Move outside bottom-center hotbar zone or customize widgets.png.',
      });
      penalty += 8;
    }

    // 3. Bedrock mobile touch controls zone (top_middle y < 24)
    if (boxesIntersect(box, mobileTopZone, 1) && el.type !== 'nameplate') {
      issues.push({
        severity: 'warn',
        category: 'safezone',
        element: el.id,
        msg: `"${el.name || el.id}" sits in Bedrock mobile touch-button zone (top-center y=0..24).`,
        fix: 'Offset y >= 26 or anchor to top_left / top_right.',
      });
      penalty += 6;
    }

    // 4. Text readability without shadow
    if ((el.type === 'text' || el.type === 'nameplate') && el.shadow === false) {
      issues.push({
        severity: 'polish',
        category: 'contrast',
        element: el.id,
        msg: `HUD text "${el.name || el.id}" has shadow disabled — can wash out over bright sky/snow.`,
        fix: 'Enable shadow: true for reliable readability across all biomes.',
      });
      penalty += 4;
    }

    // 5. Layering: text/bar drawn UNDER a panel image covering it
    if (el.type === 'text' || el.type === 'bar') {
      const coveringPanel = boxes.find(
        (other) => other.el !== el && other.el.type === 'image' && other.layer > layer && rectOverlapArea(box, other.box) > box.w * box.h * 0.4,
      );
      if (coveringPanel) {
        issues.push({
          severity: 'error',
          category: 'layering',
          element: el.id,
          msg: `"${el.name || el.id}" (layer ${layer}) is hidden behind image "${coveringPanel.el.name || coveringPanel.el.id}" (layer ${coveringPanel.layer}).`,
          fix: `Raise layer above ${coveringPanel.layer} (e.g. panel=100, bars=101, text=102).`,
        });
        penalty += 12;
      }
    }
  }

  // 6. Overlapping HUD text labels
  const textBoxes = boxes.filter((b) => b.el.type === 'text');
  for (let i = 0; i < textBoxes.length; i++) {
    for (let j = i + 1; j < textBoxes.length; j++) {
      if (boxesIntersect(textBoxes[i].box, textBoxes[j].box, 1)) {
        issues.push({
          severity: 'warn',
          category: 'overlap',
          elements: [textBoxes[i].el.id, textBoxes[j].el.id],
          msg: `HUD text "${textBoxes[i].el.name}" overlaps "${textBoxes[j].el.name}".`,
          fix: 'Separate their offsets or use studio_layout_helper.',
        });
        penalty += 8;
      }
    }
  }

  const score = Math.max(0, Math.min(100, 100 - penalty));
  return {
    group: curGroup,
    score,
    grade: gradeFromScore(score),
    elementCount: elements.length,
    issues,
  };
}
