# Dialogue Studio (DLG) — RPG NPC Dialogues for Java + Bedrock

[English](#english) · [ภาษาไทย](#ภาษาไทย)

---

## English

**Dialogue Studio** (`ui/dialogue.html` + `ui/js/dialogue_app.js`, export in `src-tauri/src/dialogue.rs`) designs RPG-style NPC dialogues — a dialogue box with portrait, name plate, typewriter text and clickable choices — that run on **both Java and Bedrock** through the **KaizerCore** plugin (`DialogueManager`, `DialogueText`).

Open it with **DLG** in the top workspace switcher (next to HUD / GUI / J2B).

### Layout
| Area | What it does |
|---|---|
| **Pages** (left) | Every page of the dialogue. Tags: **Start** (first page — where `/kcore dlg start` begins), **!** (broken link / duplicate or missing Page ID), *not linked* (no page leads here). |
| **Canvas** (center) | Live preview of the box as players see it. **Java / Bedrock HUD / Bedrock Form** switch the edition. |
| **Flow** (center) | All pages as cards with arrows (the links between pages). |
| **Page** tab (right) | NPC speaker, *What the NPC says*, *After this page* (**Choices / Next Page / End**), choices, page actions. |
| **Style** tab (right) | Template, default NPC name, nameplate / portrait / fog / numbered choices / movement lock, text colors, custom PNGs, typing speed, range, Bedrock mode, sounds. |

### Writing text
- Text fields show **colors, not codes**. Select text, then click a color swatch, the hex picker + **A**, **B** / **I**, or **Gradient** (two colors). A small color bubble also pops up over any selection. **Clear** removes colors; **`</>`** shows the raw codes.
- **Paste** `&#RRGGBB`, `<#RRGGBB>`, `&x&R&R&G&G&B&B` (Birdflop) or `&a`-style codes and they turn into colors. A pasted `\n` becomes a new line.
- **Click any text in the Canvas** (dialogue, speaker, choice) to edit it right there.
- Placeholders work everywhere: `%player_name%` and any PlaceholderAPI placeholder.
- Stored as plain codes (`&#RRGGBB`, `&l`, `&o`, `&r`…), so the exported `.yml` stays readable.

### The box size (4 lines)
The in-game text area is small: **186 px wide** (Minecraft font widths) and **4 lines**. The Canvas wraps text exactly like the game.
- Longer text is **split into parts automatically by KaizerCore** (after placeholders are filled in): the player clicks to continue; choices (and the Bedrock choice form) appear only with the last part. The Canvas shows *Part 1/2* and the Page tab shows a yellow note.
- **Split into separate pages instead** makes each part its own page (to give parts their own speaker or actions).
- A word longer than a line breaks between characters.

### Linking pages
- **After this page**: **Choices** (clickable answers), **Next Page** (click to continue), or **End**.
- Each choice: *Go to another page* / *Show a short reply & close* / *Close dialogue*; optional PAPI condition (`%player_level% >= 5`) and actions (`console:`, `player:`, `message:`, `sound:`).
- **Flow view**: drag a **●** port onto a page to link it; drop on empty space to create a linked page; click a line, then **Delete** (or the ✕) to unlink; drag cards to arrange; **Auto Layout**.
- Renaming a Page ID updates every link to it. **Edit → Make Start Page** moves a page to the start.

### Play
**▶ Play** (Canvas bar, toolstrip or **Space**) plays the dialogue like a player: typewriter, click choices to branch, click the box to continue. **■ Stop** returns to editing.

### Export
**Export** (top right, **Ctrl+E**) opens the export window (same as GUI Studio):
- Summary (pages, choices, long pages, template) and the list of files you get.
- **Geyser server** — shared with HUD and GUI Studio.
- **Java resource pack goes into**: **ItemsAdder**, **Nexo**, **Oraxen**, **CraftEngine**, or **Zip only** (no pack plugin).
- **Fix these first** (missing / duplicate Page IDs) blocks the export; **Check** lists broken links, unlinked pages and empty text.

| File in the zip | Where it goes |
|---|---|
| `plugins/KaizerCore/dialogues/<id>.yml` | Server — the dialogue |
| `<Geyser packs>/KaizerDialogue_<ns>.mcpack` | Geyser `packs/` — Bedrock box + choice form |
| ItemsAdder: `plugins/ItemsAdder/contents/<ns>_dialogue/resourcepack/` | then `/iazip` |
| Nexo: `plugins/Nexo/pack/external_packs/<ns>_dialogue/` | reload Nexo |
| Oraxen: `plugins/Oraxen/pack/` | reload Oraxen |
| CraftEngine: `plugins/CraftEngine/resources/kaizer_dialogue_<ns>/` | `/ce reload all` |
| Zip only: `KaizerDialogue_<ns>_java_pack.zip` | set as the server resource pack |

### Server setup
1. Install **`KaizerCore-1.0.8.jar`** (or newer) in `plugins/` — older versions show color codes as text and do not split long text.
2. Extract the export zip onto the server (only the pack plugin you picked is inside), apply it (`/iazip`, `/ce reload all`, …) and restart Geyser so Bedrock players download the `.mcpack`.
3. `/kcore dlg reload`, then `/kcore dlg start <id>`.

### Commands (KaizerCore)
| Command | |
|---|---|
| `/kcore dlg start <id> [page] [player]` | Start a dialogue (optionally at a page / for another player) |
| `/kcore dlg stop [player]` | Close it |
| `/kcore dlg list` | Loaded dialogues |
| `/kcore dlg reload` | Reload `plugins/KaizerCore/dialogues/` |

Use it from NPC plugins (Citizens, FancyNpcs, ZNPCs…) as a console command, e.g. `kcore dlg start kingdom_demo intro %player_name%`.

### Controls in game
- **Java**: scroll the hotbar to pick a choice, right / left click to skip or confirm, sneak to exit (unless *Block sneak exit*).
- **Bedrock (Hybrid)**: the box types on the HUD, tap / click to continue; choices open as a bottom form.

### `<id>.yml` format (written by Export, editable by hand)
```yaml
id: "kingdom_demo"
namespace: "kzdlg"
theme: "royal_kingdom"
speaker: "The King"
settings:
  typing-speed: 1          # ticks per character
  range: 5                 # closes when the player walks further (blocks)
  effect: "freeze"         # freeze | slowness | none
  answer-numbers: true
  prevent-exit: false
  prevent-skip: false
  character-name: true
  character-image: true
  background-fog: true
  bedrock-mode: "hybrid"   # hybrid | hud | form
sounds: { typing: "block.note_block.hat;0.45;1.5", selection: "ui.button.click;0.6;1.3", confirm: "entity.experience_orb.pickup;0.7;1.2" }
colors: { name: "#ffea9f", dialogue: "#fff5d6", answer: "#fff5d6", selected: "#f5c542" }
pages:
  "intro":
    lines:
      - "Welcome, brave adventurer!"
      - "Ready for the &#f5c542Royal Quest&r?"
    answers:
      "1":
        text: "Accept Quest!"
        goto: "accepted"
        condition: "%player_level% >= 5"
        actions:
          - "console:give %player_name% diamond 1"
      "2":
        text: "Maybe later."
        reply:
          - "Come back whenever you are ready!"
  "accepted":
    lines:
      - "Splendid! Take this Diamond."
```

### Using HUD, GUI and DLG packs together
All three Bedrock packs can be installed on the same Geyser server, in any order:
- **HUD** changes `hud_screen.json` → `root_panel` (inserts only), `hud_title_text` and its own `kz_*` stores; data goes through the **title**.
- **DLG** changes `hud_screen.json` → `hud_actionbar_text(_area)` and `kz_dialogue_hud`; data goes through the **actionbar**. No element in common with HUD.
- **GUI** and **DLG** both change `server_form.json`, so they write the **same shared form router** (`src-tauri/src/kz_form_router.json`): GUI menus (titles `kz:<ns>:<menu>|`) go to `kz_gui_forms`, dialogue choice forms (titles `kzdlg|`) go to `kz_dlg_forms`, every other form keeps the game's own look. Each pack writes the other's branch as a small stub that never hides the real one.
- Packs exported with **v1.1.8 or older** still replace the router on their own — **re-export both the GUI and the DLG pack** once with this version.
- J2B only changes `chest_screen.json` / `ui_common.json`, so it never meets these files.

### Several dialogues (tabs) and saving
- Save like any other program: **File → Save (Ctrl+S)**, **Save As (Ctrl+Shift+S)** (a copy under a new dialogue ID). ● on the title / tab = unsaved changes. Closing a tab or the window, or switching workspace, asks **Save / Don't Save / Cancel**. **File → Auto Save** (off by default) saves every change by itself.
- The **+** in the tab bar opens a new dialogue in its own tab (each tab is its own project; saved tabs come back on the next start). Middle click or **×** closes a tab; a saved dialogue stays in File → Open.
- **Export → "All open tabs together"** writes every open dialogue's `.yml`, **one** Bedrock pack (`KaizerDialogue_<ns>.mcpack`) and one Java pack for all of them, in the namespace of the active tab. **"Only this tab"** exports one dialogue.
- **Own PNGs** (Style → custom PNGs) no longer replace the template's pictures. A dialogue with its own pictures gets:
  - **Bedrock:** its own picture slot (0–31; the box index sent is 60 + slot) with textures in `textures/kzdlg/skins/<id>/`. Every DLG pack lists all 32 slots (stubs for the ones it does not own), so dialogue packs installed side by side never swap pictures. Pick the slot in the Export window; open tabs never share one.
  - **Java:** its own font `<ns>:skin_<id>` (`assets/<ns>/textures/dialogue/skin_<id>/`).
  - Exported alone, it gets a pack of its own: `KaizerDialogue_<ns>_<id>.mcpack`.
- The `.yml` gets `bedrock-theme-index`, `bedrock-avatar-index` and `java-skin-font` (KaizerCore 1.0.9+). This also fixes an uploaded NPC avatar that never showed on Bedrock.

### Troubleshooting
| Problem | Fix |
|---|---|
| GUI menus or dialogue choices show as a plain game form | One of the Bedrock packs was exported with v1.1.8 or older — re-export the GUI and DLG packs with this version. |
| Codes like `ff5555Farmer` / `6062ac…` show in game | KaizerCore is older than 1.0.8 — update the jar. |
| Bedrock shows "…" at the end | Text longer than 4 lines on KaizerCore < 1.0.8 — update (it then splits the text into parts). |
| Bedrock shows the vanilla actionbar / no box | The `KaizerDialogue_<ns>.mcpack` is not in Geyser's `packs/` folder, or Geyser was not restarted. |
| Java shows squares / no box | The Java pack is not applied (`/iazip`, `/ce reload all`, reload Nexo / Oraxen) or the namespace changed after export. |
| `Dialogue not found` | The `.yml` is not in `plugins/KaizerCore/dialogues/`, or run `/kcore dlg reload`. |

---

## ภาษาไทย

**Dialogue Studio** (`ui/dialogue.html` + `ui/js/dialogue_app.js` และตัว export ใน `src-tauri/src/dialogue.rs`) ใช้ออกแบบบทสนทนา NPC แบบ RPG (กล่องข้อความ, รูปโปรไฟล์, ป้ายชื่อ, ตัวอักษรพิมพ์ทีละตัว และ choice ให้คลิก) ที่เล่นได้ **ทั้ง Java และ Bedrock** ผ่านปลั๊กอิน **KaizerCore** (`DialogueManager`, `DialogueText`)

เปิดได้จากปุ่ม **DLG** ที่แถบสลับ workspace ด้านบน (ข้าง HUD / GUI / J2B)

### หน้าจอ
| ส่วน | ใช้ทำอะไร |
|---|---|
| **Pages** (ซ้าย) | รายการทุกหน้า ป้าย **Start** = หน้าแรกที่ `/kcore dlg start` เริ่ม, **!** = link เสีย / Page ID ซ้ำหรือว่าง, *not linked* = ไม่มีหน้าไหน link มา |
| **Canvas** (กลาง) | Preview กล่องแบบที่ผู้เล่นเห็น สลับ **Java / Bedrock HUD / Bedrock Form** ได้ |
| **Flow** (กลาง) | ทุกหน้าเป็นการ์ด ลูกศรคือ link ระหว่างหน้า |
| แท็บ **Page** (ขวา) | ชื่อคนพูด, *What the NPC says*, *After this page* (**Choices / Next Page / End**), choice, action ของหน้า |
| แท็บ **Style** (ขวา) | Template, ชื่อ NPC เริ่มต้น, ป้ายชื่อ / รูปโปรไฟล์ / หมอก / เลขหน้า choice / ล็อกการเดิน, สีข้อความ, PNG เอง, ความเร็วพิมพ์, ระยะ, โหมด Bedrock, เสียง |

### การเขียนข้อความ
- ช่องข้อความ **แสดงสีจริง ไม่ใช่โค้ด** เลือกข้อความแล้วกดสี, hex + **A**, **B** / **I** หรือ **Gradient** (ไล่ 2 สี) และจะมีแถบสีลอยขึ้นเหนือข้อความที่เลือกด้วย **Clear** ล้างสี, **`</>`** ดูโค้ดดิบ
- **Paste** โค้ด `&#RRGGBB`, `<#RRGGBB>`, `&x&R&R&G&G&B&B` (Birdflop) หรือ `&a` แล้วกลายเป็นสีทันที `\n` ที่ paste มาจะกลายเป็นขึ้นบรรทัดใหม่
- **คลิกข้อความใน Canvas** (ข้อความ, ชื่อคนพูด, choice) เพื่อแก้ตรงนั้นได้เลย
- ใช้ placeholder ได้ทุกที่ เช่น `%player_name%` และ PlaceholderAPI
- เก็บเป็นโค้ดธรรมดา (`&#RRGGBB`, `&l`, `&o`, `&r`…) ไฟล์ `.yml` ที่ export เลยอ่านง่าย

### ขนาดกล่อง (4 บรรทัด)
ช่องข้อความในเกมกว้าง **186 px** (ตามความกว้างตัวอักษร Minecraft) และได้ **4 บรรทัด** Canvas ตัดบรรทัดเหมือนในเกมทุกจุด
- ข้อความที่ยาวกว่านี้ **KaizerCore จะแบ่งเป็นส่วนให้เอง** (หลังแทน placeholder แล้ว) ผู้เล่นคลิกเพื่อไปต่อ choice และหน้าต่าง choice ของ Bedrock ขึ้นเฉพาะส่วนสุดท้าย Canvas จะขึ้น *Part 1/2* และแท็บ Page มีกรอบเหลืองบอก
- ปุ่ม **Split into separate pages instead** แยกแต่ละส่วนเป็นหน้าจริง (ถ้าอยากให้แต่ละส่วนมีคนพูดหรือ action ต่างกัน)
- คำที่ยาวเกินบรรทัดจะตัดกลางคำ

### การ link หน้า
- **After this page**: **Choices** (ให้เลือก), **Next Page** (คลิกไปหน้าถัดไป) หรือ **End** (จบ)
- แต่ละ choice: *Go to another page* / *Show a short reply & close* / *Close dialogue* ใส่เงื่อนไข PAPI (`%player_level% >= 5`) และ action (`console:`, `player:`, `message:`, `sound:`) ได้
- **มุมมอง Flow**: ลากจุด **●** ไปวางบนหน้าเพื่อ link, ปล่อยที่ว่างเพื่อสร้างหน้าใหม่, คลิกเส้นแล้วกด **Delete** (หรือ ✕) เพื่อลบ link, ลากการ์ดจัดตำแหน่ง, **Auto Layout**
- เปลี่ยน Page ID แล้ว link ทั้งหมดตามไปเอง **Edit → Make Start Page** ตั้งหน้าเริ่มต้น

### Play
**▶ Play** (แถบ Canvas, แถบเครื่องมือซ้าย หรือปุ่ม **Space**) เล่นแบบผู้เล่นจริง พิมพ์ทีละตัว คลิก choice เพื่อแตกเส้นทาง คลิกกล่องเพื่อไปต่อ กด **■ Stop** เพื่อกลับไปแก้

### Export
ปุ่ม **Export** (ขวาบน, **Ctrl+E**) เปิดหน้าต่าง export แบบเดียวกับ GUI Studio
- สรุป (จำนวนหน้า, choice, หน้าที่ยาว, template) และรายการไฟล์ที่จะได้
- **Geyser server** ใช้ค่าเดียวกับ HUD และ GUI Studio
- **Java resource pack goes into**: **ItemsAdder**, **Nexo**, **Oraxen**, **CraftEngine** หรือ **Zip only** (ไม่มี pack plugin)
- **Fix these first** (Page ID ว่าง / ซ้ำ) จะไม่ให้ export, **Check** แจ้ง link เสีย, หน้าที่ไม่มีใคร link มา, ข้อความว่าง

| ไฟล์ใน zip | วางที่ไหน |
|---|---|
| `plugins/KaizerCore/dialogues/<id>.yml` | เซิร์ฟ — ตัวบทสนทนา |
| `<โฟลเดอร์ packs ของ Geyser>/KaizerDialogue_<ns>.mcpack` | `packs/` ของ Geyser — กล่องและหน้าต่าง choice ฝั่ง Bedrock |
| ItemsAdder: `plugins/ItemsAdder/contents/<ns>_dialogue/resourcepack/` | แล้วสั่ง `/iazip` |
| Nexo: `plugins/Nexo/pack/external_packs/<ns>_dialogue/` | reload Nexo |
| Oraxen: `plugins/Oraxen/pack/` | reload Oraxen |
| CraftEngine: `plugins/CraftEngine/resources/kaizer_dialogue_<ns>/` | `/ce reload all` |
| Zip only: `KaizerDialogue_<ns>_java_pack.zip` | ตั้งเป็น resource pack ของเซิร์ฟ |

### ติดตั้งบนเซิร์ฟ
1. ใส่ **`KaizerCore-1.0.8.jar`** (หรือใหม่กว่า) ใน `plugins/` — เวอร์ชันเก่ากว่านี้จะแสดงโค้ดสีเป็นตัวอักษร และไม่แบ่งข้อความยาว
2. แตก zip ที่ export ลงเซิร์ฟ (ข้างในมีเฉพาะ pack plugin ที่เลือก) แล้วสั่งให้ pack plugin สร้าง pack ใหม่ (`/iazip`, `/ce reload all`, …) และ restart Geyser ให้ผู้เล่น Bedrock โหลด `.mcpack`
3. `/kcore dlg reload` แล้ว `/kcore dlg start <id>`

### คำสั่ง (KaizerCore)
| คำสั่ง | |
|---|---|
| `/kcore dlg start <id> [page] [player]` | เริ่มบทสนทนา (เลือกหน้าเริ่ม / ให้ผู้เล่นอื่นได้) |
| `/kcore dlg stop [player]` | ปิด |
| `/kcore dlg list` | รายการที่โหลดอยู่ |
| `/kcore dlg reload` | โหลด `plugins/KaizerCore/dialogues/` ใหม่ |

ใช้กับปลั๊กอิน NPC (Citizens, FancyNpcs, ZNPCs…) เป็นคำสั่ง console ได้ เช่น `kcore dlg start kingdom_demo intro %player_name%`

### การควบคุมในเกม
- **Java**: เลื่อน hotbar เพื่อเลือก choice, คลิกขวา / ซ้ายเพื่อข้ามหรือยืนยัน, ย่อตัวเพื่อออก (ยกเว้นเปิด *Block sneak exit*)
- **Bedrock (Hybrid)**: กล่องพิมพ์บน HUD แตะ / คลิกเพื่อไปต่อ choice ขึ้นเป็นหน้าต่างด้านล่าง

### รูปแบบไฟล์ `<id>.yml`
ดูตัวอย่างในส่วนภาษาอังกฤษด้านบน ไฟล์นี้ Studio เขียนให้ตอน export แต่แก้ด้วยมือได้ (`/kcore dlg reload` หลังแก้)

### ใช้ pack ของ HUD, GUI และ DLG พร้อมกัน
ลง pack Bedrock ทั้งสามตัวบนเซิร์ฟ Geyser เดียวกันได้ เรียงลำดับแบบไหนก็ได้
- **HUD** แก้ `hud_screen.json` เฉพาะ `root_panel` (แทรกเพิ่มอย่างเดียว), `hud_title_text` และ `kz_*` ของตัวเอง ส่งข้อมูลทาง **title**
- **DLG** แก้ `hud_screen.json` เฉพาะ `hud_actionbar_text(_area)` และ `kz_dialogue_hud` ส่งข้อมูลทาง **actionbar** ไม่ซ้ำกับ HUD เลย
- **GUI** กับ **DLG** แก้ `server_form.json` ทั้งคู่ จึงเขียน **ตัวจัดเส้นทางฟอร์มร่วมชุดเดียวกัน** (`src-tauri/src/kz_form_router.json`): เมนู GUI (title `kz:<ns>:<menu>|`) ไป `kz_gui_forms`, หน้าต่าง choice ของ DLG (title `kzdlg|`) ไป `kz_dlg_forms`, ฟอร์มอื่นใช้หน้าตาปกติของเกม แต่ละ pack ใส่ branch ของอีกฝั่งเป็น stub เล็ก ๆ ที่ไม่ลบของจริง
- pack ที่ export จาก **v1.1.8 หรือเก่ากว่า** ยังแทนตัวจัดเส้นทางเองอยู่ — **export pack ของ GUI และ DLG ใหม่ทั้งคู่** หนึ่งครั้งด้วยเวอร์ชันนี้
- J2B แก้แค่ `chest_screen.json` / `ui_common.json` ไม่ยุ่งกับสองไฟล์นี้

### หลายบทสนทนา (แท็บ) และการบันทึก
- บันทึกแบบโปรแกรมทั่วไป: **File → Save (Ctrl+S)** และ **Save As (Ctrl+Shift+S)** (Save As คือสำเนาใหม่ที่ใช้ ID ใหม่) จุด ● ที่ชื่อเรื่องหรือแท็บแปลว่ายังไม่บันทึก ถ้าปิดแท็บ ปิดหน้าต่าง หรือสลับ workspace ตอนยังไม่บันทึก จะถาม **Save / Don't Save / Cancel** ส่วน **File → Auto Save** บันทึกทุกการแก้ให้อัตโนมัติ (ค่าเริ่มต้นปิด)
- กด **+** ที่แถบแท็บเพื่อเปิดบทสนทนาใหม่ในแท็บของตัวเอง แต่ละแท็บเป็นโปรเจกต์แยกกัน แท็บที่บันทึกไว้จะกลับมาเองตอนเปิดโปรแกรมรอบหน้า ปิดแท็บด้วยคลิกกลางหรือ **×** ได้ บทที่บันทึกแล้วยังอยู่ใน File → Open
- **Export → "ทุกแท็บที่เปิดอยู่รวมกัน"** เขียน `.yml` ของทุกบท ได้ pack Bedrock **ไฟล์เดียว** (`KaizerDialogue_<ns>.mcpack`) และ Java pack ชุดเดียวสำหรับทุกบท ใช้ namespace ของแท็บที่เปิดอยู่ ส่วน **"เฉพาะแท็บนี้"** export บทเดียว
- **PNG ของตัวเอง** (Style → custom PNGs) จะไม่ไปแทนรูปของเทมเพลตอีกแล้ว บทที่มีรูปของตัวเองจะได้:
  - **Bedrock:** slot รูปของตัวเอง (0–31 ค่าที่ส่งคือ 60 + slot) รูปอยู่ที่ `textures/kzdlg/skins/<id>/` ทุก pack ของ DLG มีครบทั้ง 32 slot (slot ที่ไม่ใช่ของตัวเองเป็น stub) เลยลง pack หลายไฟล์พร้อมกันรูปก็ไม่สลับกัน เลือก slot ได้ในหน้า Export แท็บที่เปิดพร้อมกันจะไม่ได้ slot ซ้ำกัน
  - **Java:** font ของตัวเอง `<ns>:skin_<id>` (`assets/<ns>/textures/dialogue/skin_<id>/`)
  - ถ้า export แยก จะได้ pack ของตัวเอง `KaizerDialogue_<ns>_<id>.mcpack`
- ไฟล์ `.yml` มี `bedrock-theme-index`, `bedrock-avatar-index` และ `java-skin-font` เพิ่ม (ต้องใช้ KaizerCore 1.0.9+) แก้ปัญหารูป NPC ที่อัปโหลดเองไม่ขึ้นบน Bedrock ไปด้วย

### แก้ปัญหา
| อาการ | วิธีแก้ |
|---|---|
| เมนู GUI หรือหน้าต่าง choice ของ DLG กลายเป็นฟอร์มธรรมดา | มี pack Bedrock ที่ export จาก v1.1.8 หรือเก่ากว่า — export pack GUI และ DLG ใหม่ด้วยเวอร์ชันนี้ |
| เห็นโค้ดอย่าง `ff5555Farmer` / `6062ac…` ในเกม | KaizerCore เก่ากว่า 1.0.8 — อัปเดต jar |
| Bedrock ขึ้น "…" ท้ายข้อความ | ข้อความเกิน 4 บรรทัดบน KaizerCore < 1.0.8 — อัปเดต (จะแบ่งเป็นส่วนให้) |
| Bedrock เห็น actionbar ปกติ / ไม่มีกล่อง | ไม่ได้วาง `KaizerDialogue_<ns>.mcpack` ใน `packs/` ของ Geyser หรือยังไม่ restart Geyser |
| Java เห็นเป็นสี่เหลี่ยม / ไม่มีกล่อง | ยังไม่ได้ให้ pack plugin สร้าง pack ใหม่ (`/iazip`, `/ce reload all`, reload Nexo / Oraxen) หรือเปลี่ยน namespace หลัง export |
| `Dialogue not found` | ไฟล์ `.yml` ไม่อยู่ใน `plugins/KaizerCore/dialogues/` หรือสั่ง `/kcore dlg reload` |
