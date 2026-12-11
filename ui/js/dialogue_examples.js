/* Dialogue Studio — ready-made example dialogues (100% original content).
   Each example showcases a different feature set; users load one and adapt it. */
(function () {
  'use strict';

  const SND = {
    typing: 'block.note_block.hat;0.45;1.5',
    selection: 'ui.button.click;0.6;1.3',
    confirm: 'entity.experience_orb.pickup;0.7;1.2',
  };
  const SETTINGS = {
    typingSpeed: 1, range: 5, effect: 'freeze', answerNumbers: true,
    preventExit: false, preventSkip: false, showName: true, showPortrait: true,
    backgroundFog: true, bedrockMode: 'hybrid',
  };
  const TEX = { dialogueBg: '', portraitFrame: '', avatar: '', nameplate: '', answerBg: '' };

  function mk(id, theme, speaker, colors, pages) {
    return {
      id,
      namespace: 'kzdlg',
      geyserPlatform: 'spigot',
      theme,
      speaker,
      avatarId: theme,
      settings: { ...SETTINGS },
      sounds: { ...SND },
      colors,
      customTextures: { ...TEX },
      pages,
    };
  }
  function pg(id, lines, goto, answers, extra) {
    return {
      id, speaker: '', lines, goto: goto || '',
      preActions: [], postActions: [], exitActions: [], answers: answers || [],
      ...(extra || {}),
    };
  }
  function ans(id, text, goto, extra) {
    return {
      id, text, goto: goto || '', condition: '', reply: [], sound: '', actions: [],
      ...(extra || {}),
    };
  }

  const ROYAL = { name: '#ffea9f', dialogue: '#fff5d6', answer: '#fff5d6', selected: '#f5c542' };
  const PARCHMENT = { name: '#fef3c7', dialogue: '#3f2e1d', answer: '#3f2e1d', selected: '#d97706' };
  const GROVE = { name: '#dcf7a8', dialogue: '#eefbe2', answer: '#eefbe2', selected: '#a8e063' };
  const CYBER = { name: '#7ef0ff', dialogue: '#d9f6ff', answer: '#d9f6ff', selected: '#22d3ee' };
  const VOID = { name: '#e3b3ff', dialogue: '#f0e4ff', answer: '#f0e4ff', selected: '#c084fc' };
  const FROST = { name: '#0e2a40', dialogue: '#122c44', answer: '#122c44', selected: '#0369a1' };

  window.DLG_EXAMPLES = [
    {
      key: 'royal_quest',
      name: 'The Royal Quest',
      desc: 'Classic quest-giver NPC: branching accept / reward / decline paths.',
      features: 'Branching choices · PAPI level condition · console rewards',
      project: mk('royal_quest', 'royal_kingdom', 'King Aldric', ROYAL, [
        pg('intro', [
          'Ah, a brave soul enters my',
          '&#f5c542royal court&r! The Void',
          'Sovereign threatens us all.',
        ], '', [
          ans('1', 'I accept your quest!', 'accepted', { sound: 'entity.experience_orb.pickup;0.7;1.2' }),
          ans('2', 'What is the reward?', 'reward'),
          ans('3', '(Lv 10+) I am ready NOW!', 'training', { condition: '%player_level% >= 10' }),
          ans('4', 'I must decline.', '', { reply: ['Then leave my sight...', '&7The king sighs deeply.'] }),
        ]),
        pg('reward', [
          '&#f5c5425,000 coins&r, a royal crown,',
          'and the gratitude of the',
          'whole kingdom, adventurer!',
        ], 'intro'),
        pg('accepted', [
          'Splendid! Take this diamond',
          'as a token. &#55ffffMay fortune',
          'guide your blade&r, hero!',
        ], '', [], {
          postActions: ['console:give %player_name% diamond 1', 'message:&aQuest accepted: The Void Sovereign'],
        }),
        pg('training', [
          'Eager, are we? Then steel',
          'yourself — the &#c084fcVoid Rift&r',
          'opens when midnight falls...',
        ], '', [], {
          postActions: ['console:effect give %player_name% minecraft:strength 60 1'],
        }),
      ]),
    },
    {
      key: 'martas_store',
      name: "Marta's General Store",
      desc: 'Friendly shopkeeper with buy actions, a rumor page and a looping menu.',
      features: 'Shop loop · buy/sell console actions · rumor side-page',
      project: mk('martas_store', 'warm_parchment', 'Marta', PARCHMENT, [
        pg('intro', [
          'Welcome, dearie! Fine wares',
          'at fair prices. What can I',
          'do for you today?',
        ], '', [
          ans('1', 'Buy bread &#d97706(2 gold)&r', 'intro', {
            actions: ['console:eco take %player_name% 2', 'console:give %player_name% bread 1'],
            reply: ['Here you go, fresh baked!'],
          }),
          ans('2', 'Buy compass &#d97706(25 gold)&r', 'intro', {
            actions: ['console:eco take %player_name% 25', 'console:give %player_name% compass 1'],
            reply: ['Never lose your way again!'],
          }),
          ans('3', 'Heard any rumors?', 'rumor'),
          ans('4', 'Just browsing.', '', { reply: ['Take your time, dearie!'] }),
        ]),
        pg('rumor', [
          'They say the &#c084fcVoid&r whispers',
          'near the old mine at night.',
          'Careful down there, dearie.',
        ], 'intro'),
      ]),
    },
    {
      key: 'grove_spirit',
      name: 'Spirit of the Grove',
      desc: 'Pure story chain with no early choices, auto-split long text and a trial.',
      features: 'Story chain (goto) · long text auto-parts · trial reward',
      project: mk('grove_spirit', 'emerald_grove', 'Spirit of the Grove', GROVE, [
        pg('intro', [
          '*the leaves rustle softly*',
          '&#a8e063Who walks my grove&r with',
          'such heavy boots, and such',
          'a heavy heart? Speak, little',
          'wanderer — the forest is',
          'listening to every word.',
        ], 'voice'),
        pg('voice', [
          'Few mortals hear my voice.',
          'Fewer still deserve the',
          '&#55ff55blessing of the forest&r.',
        ], 'trial'),
        pg('trial', [
          'Prove your heart is pure:',
          'plant back what was taken,',
          'and the grove shall remember.',
        ], '', [
          ans('1', 'I accept your trial.', '', {
            actions: ['console:give %player_name% oak_sapling 3'],
            reply: ['Plant them beyond the river.'],
            sound: 'entity.experience_orb.pickup;0.7;1.2',
          }),
          ans('2', 'I only came to look.', '', { reply: ['Then look kindly, traveler.'] }),
        ]),
      ]),
    },
    {
      key: 'cypher_terminal',
      name: 'CYPHER-7 Terminal',
      desc: 'Sci-fi access terminal with a permission-gated choice and PAPI player name.',
      features: 'perm: condition · %player_name% in text · diagnostics loop',
      project: mk('cypher_terminal', 'cyber_neon', 'CYPHER-7', CYBER, [
        pg('intro', [
          '[ACCESS TERMINAL v7.2]',
          '&#22d3eeIDENTITY VERIFIED&r:',
          '%player_name% — select input.',
        ], '', [
          ans('1', 'Open vault door', '', {
            condition: 'perm:kaizer.vault',
            actions: ['console:doors open vault_01'],
            reply: ['&#22d3ee[VAULT DOOR OPEN]'],
          }),
          ans('2', 'Download sector data', '', {
            actions: ['message:&7Downloading... &a100% complete'],
            reply: ['[DATA SAVED TO PDA]'],
          }),
          ans('3', 'Run diagnostics', 'diag'),
          ans('4', 'Log out', '', { reply: ['[SESSION ENDED]'] }),
        ]),
        pg('diag', [
          '&#55ff55SYSTEMS NOMINAL&r — core 98%,',
          'shields 100%. All &#ff5555ANOMALIES&r',
          'are... contained. Probably.',
        ], 'intro'),
      ]),
    },
    {
      key: 'void_warlock',
      name: 'The Void Warlock',
      desc: 'Dark moral choice: nested branching paths that converge again.',
      features: 'Nested branching · converging paths · dramatic colors',
      project: mk('void_warlock', 'void_arcane', 'The Void Warlock', VOID, [
        pg('intro', [
          'You seek &#c084fcpower&r, mortal?',
          'I can taste it on you —',
          'hungry. Ambitious. &#ff5555Perfect&r.',
        ], '', [
          ans('1', 'Teach me the dark arts.', 'pact'),
          ans('2', 'I only want knowledge.', 'knowledge'),
          ans('3', 'Never mind. I am leaving.', '', { reply: ['The void never forgets you...'] }),
        ]),
        pg('pact', [
          'Then sign in &#ff5555shadow&r: your',
          'strength will triple — but',
          'your &#55ffffheart&r grows cold.',
        ], '', [
          ans('1', 'I accept the pact!', '', {
            actions: ['console:effect give %player_name% minecraft:strength 300 2', 'message:&5Darkness courses through you...'],
            reply: ['It is done. &#ff5555Use it well&r.'],
            sound: 'entity.wither.ambient;0.6;0.8',
          }),
          ans('2', 'This price is too high.', 'regret'),
        ]),
        pg('knowledge', [
          'Knowledge? Hah! Then learn',
          'this: the void answers only',
          'those who &#c084fcsacrifice&r first.',
        ], 'intro'),
        pg('regret', [
          'Wise... or cowardly?',
          'Return when your resolve',
          '&#ff5555hardens&r, little mortal.',
        ], ''),
      ]),
    },
    {
      key: 'frost_fisher',
      name: 'Frost Fisher Torvald',
      desc: 'Light icy theme demo: cozy small-talk, a bait shop loop and fishing tips.',
      features: 'Light theme · shop loop · friendly small-talk replies',
      project: mk('frost_fisher', 'frost_citadel', 'Torvald', FROST, [
        pg('intro', [
          'Ho! Cold day for fishing,',
          'eh? The ice is thick and the',
          '&#0369a1silver trout&r are biting!',
        ], '', [
          ans('1', 'Any fishing tips?', 'tips'),
          ans('2', 'Buy bait &#0369a1(5 gold)&r', 'intro', {
            actions: ['console:eco take %player_name% 5', 'console:give %player_name% fishing_bait 3'],
            reply: ['Fresh worms, best in the north!'],
          }),
          ans('3', 'Stay warm out here!', '', { reply: ['Ha! You too, friend!'] }),
        ]),
        pg('tips', [
          'Fish where the ice cracks',
          'sing — soft and low. And',
          'never rush a big catch!',
        ], 'intro'),
      ]),
    },
  ];
})();
