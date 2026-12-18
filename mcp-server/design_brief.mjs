// Design brief: what to ask the user before building a GUI menu or a HUD, and how the answers
// turn into concrete settings (art_generate_ui_kit arguments, layout, motion, typography).
// Used by the gui_design_brief tool, either as an MCP elicitation form (when the client supports
// it) or as questions the AI asks in chat.

export const BRIEF_STYLES = [
  { value: 'bedrock_ore', label: 'Bedrock new UI (Ore UI): flat, clean, 1 px dark outline' },
  { value: 'dark_fantasy', label: 'Dark fantasy: obsidian purple, gold trim, gems' },
  { value: 'cyberpunk', label: 'Cyberpunk: navy, neon cyan, scanlines, sharp corners' },
  { value: 'anime_glass', label: 'Anime glass: soft frosted glass, pastel pink, rounded' },
  { value: 'cozy_pixel', label: 'Cozy pixel: warm wood, honey gold, bevel pixel borders' },
  { value: 'esports_minimal', label: 'Esports minimal: matte charcoal, sky blue stripe, tight' },
  { value: 'parchment_rpg', label: 'Parchment RPG: aged paper, brass corners, cream text' },
  { value: 'surprise', label: 'Surprise me: pick from the mood' },
];

export const BRIEF_COLORS = {
  theme: null,
  gold: '#e8b52c',
  green: '#3c8527',
  lime: '#7cc43a',
  cyan: '#22d3ee',
  blue: '#2e6be6',
  purple: '#8648d8',
  pink: '#e0559f',
  red: '#c33636',
  orange: '#e5822a',
  white: '#f4f4f5',
};

const GUI_PURPOSES = [
  ['main_hub', 'Main hub / server menu'],
  ['shop', 'Shop (buy / sell items)'],
  ['warps', 'Warps / teleports'],
  ['kits', 'Kits'],
  ['daily_rewards', 'Daily rewards / calendar'],
  ['leaderboard', 'Leaderboard / top players'],
  ['crate', 'Crate / lucky spin'],
  ['settings', 'Settings / toggles'],
  ['profile', 'Player profile / stats'],
  ['other', 'Something else (describe in notes)'],
];

const HUD_PURPOSES = [
  ['rpg_status', 'RPG status (HP, mana, level, money)'],
  ['survival_plus', 'Survival+ (health, food, coords, time)'],
  ['pvp', 'PvP / minigame (kills, streak, timer)'],
  ['minimal', 'Minimal (only what is needed)'],
  ['other', 'Something else (describe in notes)'],
];

const q = (key, title, question, options, extra = {}) => ({ key, title, question, type: 'enum', options: options.map(([value, label]) => ({ value, label })), ...extra });

/** All questions for a workspace, in the order they should be asked */
export function briefQuestions(workspace = 'gui') {
  const hud = workspace === 'hud';
  return [
    q('purpose', 'What is it for?', hud ? 'What kind of HUD do you want?' : 'What is this menu for?', hud ? HUD_PURPOSES : GUI_PURPOSES, { required: true }),
    q('style', 'Style', 'Which look do you want?', BRIEF_STYLES.map((s) => [s.value, s.label]), { required: true }),
    q('mood', 'Mood', 'What feeling should it give?', [
      ['clean', 'Clean and simple'],
      ['epic', 'Epic / heroic'],
      ['dark', 'Dark and serious'],
      ['cute', 'Cute / soft'],
      ['cozy', 'Cozy / warm'],
      ['techy', 'Techy / futuristic'],
      ['playful', 'Playful / colourful'],
    ]),
    q('accent', 'Main colour', 'Which main (accent) colour?', Object.keys(BRIEF_COLORS).map((k) => [k, k === 'theme' ? 'Whatever fits the style' : k[0].toUpperCase() + k.slice(1)])),
    ...(hud ? [] : [
      q('density', 'Layout', 'How packed should it be?', [
        ['spacious', 'Spacious: few big buttons'],
        ['balanced', 'Balanced'],
        ['compact', 'Compact: many items on one page'],
      ]),
      q('size', 'Size', 'How big is the menu on screen?', [
        ['small', 'Small (about 220 x 160)'],
        ['medium', 'Medium (about 320 x 200)'],
        ['large', 'Large (about 400 x 260)'],
      ]),
      q('platform', 'Players', 'Who will use it most?', [
        ['both', 'Java and Bedrock'],
        ['java', 'Mostly Java'],
        ['bedrock', 'Mostly Bedrock (phones too)'],
      ]),
      q('javaMode', 'Java menu style', 'On Java, floating hologram or Real mouse window (1.21.6+)?', [
        ['hologram', 'Floating hologram (default: animations, 3D models, roulette, maps)'],
        ['mouse', 'Real mouse window (native cursor + blur: best for shops and settings, 1.21.6+)'],
      ]),
    ]),
    q('motion', 'Animation', 'How much animation?', [
      ['none', 'None'],
      ['subtle', 'Subtle (fade / small pop)'],
      ['lively', 'Lively (bounce, pulse, cascade)'],
    ]),
    { key: 'notes', title: 'Anything else?', question: 'Anything else? Items, page names, a server name, a picture or game it should look like…', type: 'string' },
  ];
}

const DEFAULTS = { mood: 'clean', accent: 'theme', density: 'balanced', size: 'medium', platform: 'both', javaMode: 'hologram', motion: 'subtle', notes: '' };

/** Which questions still need an answer (required ones always, optional ones only when ask_all) */
export function missingQuestions(answers = {}, workspace = 'gui', askAll = true) {
  const plat = String(answers.platform || '').trim().toLowerCase();
  return briefQuestions(workspace).filter((qq) => {
    if (qq.key === 'javaMode' && plat === 'bedrock') return false;
    const v = answers[qq.key];
    if (v != null && String(v).trim() !== '') return false;
    return askAll || qq.required;
  });
}

/** MCP elicitation requestedSchema (flat object of primitives; enums carry enumNames) */
export function elicitationSchema(questions) {
  const properties = {};
  const required = [];
  for (const qq of questions) {
    if (qq.type === 'enum') {
      properties[qq.key] = {
        type: 'string',
        title: qq.title,
        description: qq.question,
        enum: qq.options.map((o) => o.value),
        enumNames: qq.options.map((o) => o.label),
      };
    } else {
      properties[qq.key] = { type: 'string', title: qq.title, description: qq.question, maxLength: 500 };
    }
    if (qq.required) required.push(qq.key);
  }
  return { type: 'object', properties, ...(required.length ? { required } : {}) };
}

/** Questions as plain text the AI can paste into chat (one numbered list) */
export function chatQuestions(questions) {
  return questions.map((qq, i) => {
    const opts = qq.type === 'enum' ? ` Options: ${qq.options.map((o) => `${o.value} (${o.label})`).join(' · ')}` : '';
    return `${i + 1}. ${qq.question}${opts}`;
  }).join('\n');
}

const MOOD_TO_STYLE = { clean: 'bedrock_ore', epic: 'dark_fantasy', dark: 'cyberpunk', cute: 'anime_glass', cozy: 'cozy_pixel', techy: 'cyberpunk', playful: 'anime_glass' };
const SIZES = { small: [220, 160], medium: [320, 200], large: [400, 260] };

/** Normalise free answers ("Cyber Punk", "#ff00aa", "big") to known values */
function norm(key, value, workspace) {
  if (value == null) return value;
  const s = String(value).trim();
  if (key === 'notes') return s;
  const low = s.toLowerCase().replace(/[\s-]+/g, '_');
  const qq = briefQuestions(workspace).find((x) => x.key === key);
  if (key === 'accent' && /^#?[0-9a-f]{6}$/i.test(s)) return s.startsWith('#') ? s : `#${s}`;
  if (!qq || qq.type !== 'enum') return s;
  const flat = (x) => x.replace(/_/g, '');
  const hit = qq.options.find((o) => o.value === low || flat(o.value) === flat(low))
    || (low.length >= 3 && qq.options.find((o) => flat(low).includes(flat(o.value)) || flat(o.value).includes(flat(low))))
    || (s.length >= 3 && qq.options.find((o) => o.label.toLowerCase().includes(s.toLowerCase())));
  if (hit) return hit.value;
  if (key === 'size') return /big|large|l$/.test(low) ? 'large' : /small|tiny|s$/.test(low) ? 'small' : 'medium';
  if (key === 'style' && /ore|bedrock|vanilla|mojang/.test(low)) return 'bedrock_ore';
  return key === 'purpose' ? 'other' : undefined;
}

/**
 * Answers → spec the AI follows while building.
 * Unknown / missing optional answers fall back to DEFAULTS.
 */
export function buildDesignSpec(rawAnswers = {}, workspace = 'gui') {
  const a = { ...DEFAULTS };
  for (const [k, v] of Object.entries(rawAnswers || {})) {
    const n = norm(k, v, workspace);
    if (n !== undefined && n !== '') a[k] = n;
  }
  if (!a.purpose) a.purpose = workspace === 'hud' ? 'rpg_status' : 'main_hub';
  let theme = a.style && a.style !== 'surprise' ? a.style : (MOOD_TO_STYLE[a.mood] || 'bedrock_ore');
  if (!BRIEF_STYLES.some((s) => s.value === theme) || theme === 'surprise') theme = 'bedrock_ore';
  const accentHex = /^#/.test(a.accent || '') ? a.accent : BRIEF_COLORS[a.accent] || null;
  const isMouse = workspace !== 'hud' && a.javaMode === 'mouse';
  const [pw, ph] = isMouse
    ? (a.size === 'small' ? [388, 162] : a.size === 'large' ? [600, 279] : [388, 243])
    : (SIZES[a.size] || SIZES.medium);

  const dens = {
    spacious: { gridGap: 12, outerMargin: 16, button: [120, 28], card: [104, 88], columns: 3 },
    balanced: { gridGap: 8, outerMargin: 12, button: [96, 24], card: [88, 76], columns: 4 },
    compact: { gridGap: 4, outerMargin: 8, button: [80, 20], card: [64, 60], columns: 6 },
  }[a.density] || { gridGap: 8, outerMargin: 12, button: [96, 24], card: [88, 76], columns: 4 };

  const layoutByPurpose = {
    main_hub: 'Title bar on top, then a grid of big category buttons (icon + label), close button top-right.',
    shop: `Title + balance text, a grid of item cards (${dens.columns} columns: item, name, price, Buy button; use group + repeat with {i}), Back / Close at the bottom.`,
    warps: 'Title, then a list or grid of warp buttons (icon + name + short hint), Back / Close.',
    kits: 'Title, kit cards with item preview + cooldown text ({cooldown:key}) + Claim button (cooldown:24h@key), Back.',
    daily_rewards: 'Title, a 7-day row or calendar grid of reward cards (claimed / today / locked states), Claim button with cooldown:24h@daily.',
    leaderboard: 'Title, a top-10 list of rows (rank, player head, name, value via PAPI), highlight top 3, Close.',
    crate: 'Title, a roulette element with rewards, a Spin button (spin:<id>), key count text, Close.',
    settings: 'Title, rows of label + switch button (toggleVar / togglePapi with on and off pictures), Back.',
    profile: 'Player model or head on the left, stats on the right (PAPI values), buttons for sub pages.',
    other: 'Follow the notes from the user.',
    rpg_status: 'Top-left panel: head, name, level, HP bar + mana bar (16-step), money text. Keep the hotbar area clear.',
    survival_plus: 'Small panels: health / food bars, coords, world time; nothing over the hotbar.',
    pvp: 'Top-center kill / streak counters (not over the mobile buttons area), timer, small and high contrast.',
    minimal: 'Only one small panel with the few values the user asked for.',
  };

  const motion = {
    none: { menu: { open: 'none', cascade: 'none' }, buttonHover: 'none' },
    subtle: { menu: { open: 'fade', openMs: 0, cascade: 'fade', cascadeMs: 0, cascadeGap: 30 }, buttonHover: 'grow' },
    lively: { menu: { open: 'pop', openMs: 0, cascade: 'rise', cascadeMs: 0, cascadeGap: 45 }, buttonHover: 'grow', loopOnFocalElement: 'breathe' },
  }[a.motion] || { menu: { open: 'fade', cascade: 'fade', cascadeGap: 30 }, buttonHover: 'grow' };

  const platformNotes = {
    both: 'Design once: Java shows the hologram + cursor, Bedrock gets the server form. Keep labels short (Bedrock form buttons).',
    java: 'Java first: hover pictures and hover motion matter most.',
    bedrock: 'Bedrock first: big touch targets (buttons >= 36 x 22), short labels, high contrast for phones.',
  }[a.platform] || '';
  const realMouseNotes = isMouse
    ? 'Real mouse (Minecraft Dialog 1.21.6+): set javaMode="mouse" on upsert_menu. Width <= 388 fits all screens, height & button y/h should be multiples of 9. Supported: panels, buttons, static/live text, player_head, still items, input boxes (native dialog input), toggles, visibility, tooltips. Do NOT use player_model, roulette, map, scroll_area, hover animations, or live text scales != 1.0.'
    : '';

  const kitArgs = {
    theme,
    ...(accentHex ? { accent_color: accentHex } : {}),
    panel_width: pw,
    panel_height: ph,
    card_width: dens.card[0],
    card_height: dens.card[1],
    button_width: dens.button[0],
    button_height: dens.button[1],
    attach_to_project: true,
  };

  const styleLabel = (BRIEF_STYLES.find((s) => s.value === theme) || {}).label || theme;
  return {
    answers: a,
    theme,
    accentColor: accentHex,
    summary: `${workspace === 'hud' ? 'HUD' : 'Menu'} for "${a.purpose}" in ${styleLabel}${accentHex ? `, accent ${accentHex}` : ''}, ${a.mood} mood${workspace === 'hud' ? '' : `, ${a.density} layout, ${a.size} (${pw} x ${ph})`}, ${a.motion} motion${a.notes ? `. Notes: ${a.notes}` : ''}.`,
    art_generate_ui_kit: kitArgs,
    layout: {
      menuSize: workspace === 'hud' ? [480, 270] : [pw, ph],
      gridGap: dens.gridGap,
      outerMargin: dens.outerMargin,
      columns: dens.columns,
      plan: layoutByPurpose[a.purpose] || layoutByPurpose.other,
    },
    typography: { titleScale: a.density === 'compact' ? 1.4 : 1.6, headerScale: 1.2, bodyScale: 1.0, shadow: true },
    motion,
    platformNotes,
    ...(realMouseNotes ? { realMouseNotes } : {}),
    ...(theme === 'bedrock_ore' ? { studioHint: 'The user can also restyle any picture later in GUI Studio with the Style of a panel in Properties, or Insert → Shape, Icon or Preset… (same flat Bedrock look, any colour, normal / hover / pressed / disabled).' } : {}),
    nextSteps: workspace === 'hud'
      ? ['Tell the user the summary in one line.', 'Build the HUD with art_generate_bar_set / art_compose_layers in this style and accent.', 'hud_validate + studio_capture_preview (overlay "safezones", then "none").']
      : ['Tell the user the summary in one line.', `art_generate_ui_kit with the arguments in art_generate_ui_kit.`, 'upsert_menu (size from layout.menuSize) + gui_batch_elements following layout.plan, typography and the kit tokens.', 'gui_set_animation target "menu" with motion.menu; button hover from motion.buttonHover.', 'gui_review_menu until score >= 88, then studio_capture_preview.'],
  };
}
