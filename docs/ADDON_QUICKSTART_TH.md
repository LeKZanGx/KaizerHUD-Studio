# คู่มือเริ่มต้นสร้าง KaizerCore Addon (เข้าใจง่ายใน 5 นาที)

> ใช้สำหรับสร้างระบบเกม / เชื่อมต่อปลั๊กอินอื่นเข้ากับเมนูของ **KaizerHUD Studio + KaizerCore**  
> เขียนครั้งเดียว **ใช้งานได้ทั้ง Java (Real Mouse / Hologram) และ Bedrock (Dynamic HUD / Form) อัตโนมัติ**

---

## 1. หลักการทำงานแบบเห็นภาพ

```text
[ GUI Studio ]  ─── ออกแบบหน้าตา UI (ปุ่ม, ข้อความ, ไอเทม, Tooltip) ───► Export (.yml + RP + .mcpack)
                                                                                 │
                                                                                 ▼
[ KaizerCore ]  ◄── โหลด Addon จาก plugins/KaizerCore/addons/*.jar ────── [ Addon ของคุณ (.jar) ]
      │                                                                     • รับการกดปุ่ม (Action)
      ▼                                                                     • ส่งข้อความ/ตัวเลขสด (Var)
 ผู้เล่น Java & Bedrock                                                     • ส่งไอเทมสด (Item)
 (แสดงผลเหมือนกันอัตโนมัติ)                                                 • ส่ง Tooltip สด (Tooltip)
```

**สรุปสั้นๆ:**
- **คุณไม่ต้องยุ่งกับ Resource Pack, Java Dialog หรือ Bedrock JSON UI เลย** — KaizerCore จัดการให้หมด
- คุณแค่เขียน **ลอจิก Java ธรรมดา** ว่ากดปุ่มนี้แล้วทำอะไร / ตัวแปรนี้แสดงค่าอะไร / ช่องนี้โชว์ไอเทมอะไร

---

## 2. โครงสร้างโปรเจกต์ Addon (แค่ 3 ไฟล์)

```text
MyKaizerAddon/
├── pom.xml
└── src/main/
    ├── resources/
    │   └── addon.yml
    └── java/com/example/myaddon/
        └── MyAddon.java
```

### ไฟล์ที่ 1: `pom.xml` (Java 21 + Paper API 1.21+)
```xml
<project xmlns="http://maven.apache.org/POM/4.0.0">
    <modelVersion>4.0.0</modelVersion>
    <groupId>com.example</groupId>
    <artifactId>MyKaizerAddon</artifactId>
    <version>1.0.0</version>

    <properties>
        <java.version>21</java.version>
        <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
    </properties>

    <repositories>
        <repository>
            <id>papermc-repo</id>
            <url>https://repo.papermc.io/repository/maven-public/</url>
        </repository>
    </repositories>

    <dependencies>
        <dependency>
            <groupId>io.papermc.paper</groupId>
            <artifactId>paper-api</artifactId>
            <version>1.21.11-R0.1-SNAPSHOT</version>
            <scope>provided</scope>
        </dependency>
        <!-- ชี้ไปที่ KaizerCore.jar (ใช้ systemPath หรือ mvn install เข้า local repo ก็ได้) -->
        <dependency>
            <groupId>kz.kaizercore</groupId>
            <artifactId>KaizerCore</artifactId>
            <version>1.1.1</version>
            <scope>provided</scope>
        </dependency>
    </dependencies>
</project>
```

### ไฟล์ที่ 2: `src/main/resources/addon.yml`
```yaml
id: my_addon                   # ชื่อ ID ภาษาอังกฤษตัวเล็ก ห้ามซ้ำกับ Addon อื่น
name: My Custom Addon          # ชื่อที่แสดงใน /kcore addons list
version: "1.0.0"
main: com.example.myaddon.MyAddon
author: YourName
description: ระบบเสริมสำหรับ KaizerCore
api-version: "1.2"
depend: []                     # ปลั๊กอินที่บังคับต้องมี เช่น [Vault]
softdepend: []                 # ปลั๊กอินเสริม (มีก็ได้ ไม่มีก็ได้)
```

### ไฟล์ที่ 3: `MyAddon.java` (`extends KaizerAddon`)
```java
package com.example.myaddon;

import kz.kaizercore.api.addon.ActionContext;
import kz.kaizercore.api.addon.ActionResult;
import kz.kaizercore.api.addon.KaizerAddon;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

public final class MyAddon extends KaizerAddon {

    @Override
    public void onEnable() {
        // 1) ดักการกดปุ่มที่มี Action ขึ้นต้นด้วย "myaddon:"
        registerAction("myaddon", this::onAction);

        // 2) ส่งค่าตัวแปรสดสำหรับข้อความที่ขึ้นต้นด้วย "{myaddon_"
        registerVarProvider("myaddon_", this::getVar);

        // 3) ส่งไอเทมสดสำหรับช่อง Item ที่ขึ้นต้นด้วย "myaddon:"
        registerItemProvider("myaddon", this::getItem);

        // 4) ส่ง Tooltip สดสำหรับปุ่มที่ใส่ Tooltip ขึ้นต้นด้วย "myaddon:"
        registerTooltipProvider("myaddon", this::getTooltip);

        logger().info("MyAddon พร้อมใช้งานแล้ว!");
    }

    private ActionResult onAction(ActionContext ctx) {
        Player p = ctx.player();

        // เช่น ปุ่มใส่ Action ว่า "myaddon:claim:1"
        // ctx.sub() = "claim" | ctx.rest() = "1"
        if ("claim".equalsIgnoreCase(ctx.sub())) {
            p.getInventory().addItem(new ItemStack(Material.DIAMOND, 1));
            p.sendMessage(Component.text("รับเพชร 1 เม็ดแล้ว!", NamedTextColor.GREEN));
            ctx.refresh(); // รีเฟรชหน้าจอสดทันที (ไม่ปิดเมนู)
            return ActionResult.STAY;
        }

        // ตัวอย่างเปิดกล่องให้ผู้เล่นพิมพ์ข้อความ (Java Dialog / Bedrock CustomForm อัตโนมัติ)
        if ("rename".equalsIgnoreCase(ctx.sub())) {
            api().openInput(p, "&bตั้งชื่อใหม่", "", typed -> {
                p.sendMessage(Component.text("คุณพิมพ์ว่า: " + typed, NamedTextColor.AQUA));
                ctx.refresh();
            });
            return ActionResult.SWITCHED;
        }

        return ActionResult.STAY; // STAY = เปิดเมนูต่อ | CLOSE = ปิดเมนู | SWITCHED = สลับหน้าแล้ว
    }

    private String getVar(Player p, String key) {
        if ("myaddon_points".equals(key)) return "1,500";
        if ("myaddon_rank".equals(key)) return "&6VIP";
        return null;
    }

    private ItemStack getItem(Player p, String arg) {
        if ("reward".equalsIgnoreCase(arg)) return new ItemStack(Material.EMERALD, 3);
        return new ItemStack(Material.DIAMOND, 1);
    }

    private Component getTooltip(Player p, String arg) {
        return Component.text("รางวัลพิเศษ #" + arg, NamedTextColor.GOLD)
                .append(Component.newline())
                .append(Component.text("คลิกเพื่อรับของทันที!", NamedTextColor.GREEN));
    }

    @Override
    public void onReload() {
        // ถูกเรียกตอนแอดมินพิมพ์ /kcore reload (รีโหลดไฟล์ config ของคุณตรงนี้)
    }

    @Override
    public void onDisable() {
        // Hooks และ Bukkit Listener ทั้งหมดที่ลงทะเบียนผ่าน KaizerAddon จะถูกลบให้อัตโนมัติ
    }
}
```

---

## 3. วิธีผูกใน GUI Studio (4 จุดหลัก)

| อยากใช้ฟีเจอร์ไหน | ใส่ใน GUI Studio ช่องไหน | ตัวอย่างที่พิมพ์ใส่ | โค้ดฝั่ง Addon ที่รับงาน |
|---|---|---|---|
| กดปุ่มแล้วรันโค้ด | **Button → Actions** | `myaddon:claim:1` | `registerAction("myaddon", ctx -> ...)` |
| แสดงข้อความ/ตัวเลขสด | **Text / Label** | `แต้ม: {myaddon_points}` | `registerVarProvider("myaddon_", (p, key) -> ...)` |
| โชว์ไอเทมเปลี่ยนตามคน | **Item → Item ID** | `myaddon:reward` | `registerItemProvider("myaddon", (p, arg) -> ...)` |
| Tooltip หลายบรรทัดสด | **Button → Tooltip** | `myaddon:1` | `registerTooltipProvider("myaddon", (p, arg) -> ...)` |

---

## 4. เครื่องมือช่วยที่มีมาให้ใน `KaizerAddon`

- **`dataFolder()`** — โฟลเดอร์เก็บไฟล์ config/data ของ Addon (`plugins/KaizerCore/addons/<id>/`)
- **`saveResourceIfAbsent("config.yml")`** — ก๊อปไฟล์เริ่มต้นจากใน JAR ออกมาที่ `dataFolder()` ถ้ายังไม่มี
- **`extractDefaultMenus("menus")`** — แตกไฟล์เมนู `.yml` เริ่มต้นจากใน JAR ไปที่ `plugins/KaizerCore/gui/` อัตโนมัติ
- **`registerListener(listener)`** — ลงทะเบียน Bukkit Event Listener (ถอดออกให้เองตอนรีโหลด/ปิด)
- **`api().openInput(p, title, initial, cb)`** — เปิดกล่องรับข้อความข้ามแพลตฟอร์ม (Java Dialog + Bedrock Form + Chat)
- **`api().runEntity(p, task)` / `api().runAsync(task)`** — รันงานปลอดภัยทั้ง Paper และ Folia
- **`ctx.isBedrock()`** — เช็คว่าผู้เล่นที่กดปุ่มเป็น Bedrock หรือ Java
- **`ctx.open("menu_id")` / `ctx.close()` / `ctx.refresh()`** — สั่งสลับหน้า ปิดเมนู หรือรีเฟรชสด

---

## 5. วิธีติดตั้งและ Hot-Reload (ไม่ต้องรีสตาร์ตเซิร์ฟ)

1. บิลด์โปรเจกต์เป็นไฟล์ `.jar` แล้วนำไปวางใน:
   ```text
   plugins/KaizerCore/addons/MyKaizerAddon-1.0.0.jar
   ```
2. พิมพ์คำสั่งในเกมหรือ Console:
   - `/kcore addons reload` — โหลด Addon ใหม่ทั้งหมด (หรือ `/kcore addons reload my_addon` เฉพาะตัว)
   - `/kcore addons list` — ดูรายชื่อ Addon ที่ทำงานอยู่
   - `/kcore addons info my_addon` — ดูว่า Addon ลงทะเบียน hook อะไรไว้บ้าง

> **Hot-Reload บน Windows ไม่ติด File Lock:** KaizerCore รัน Addon จากไฟล์สำเนาใน `.runtime/` ทำให้สามารถลาก `.jar` เวอร์ชันใหม่มาวางทับแล้วกด `/kcore addons reload` ได้ทันทีโดยไม่ต้องปิดเซิร์ฟ

---

## 6. ข้อควรระวังเล็กน้อย

- **ห้ามใช้ prefix ที่ชนกับคำสั่งหลักของ KaizerCore**: `open`, `close`, `back`, `next`, `prev`, `cmd`, `console`, `msg`, `sound`, `buy`, `sell`, `ah`, `sk`, `input`, `minecraft`, `ia`, `nexo`, `oraxen`, `ce`
- **ถ้าเซิร์ฟใช้ Skript ด้วย**: สามารถสั่งให้ปุ่มรัน `sk:<ชื่อ>:<ค่า>` แล้วเขียนรับในไฟล์ `.sk` ด้วย `on kaizer action "<ชื่อ>":` ได้เลย
- **โค้ดตัวอย่างเต็มพร้อมบิลด์**: ดูได้ในโฟลเดอร์ `plugins/KaizerAddon-Example/` (`DailyRewardsAddon.java` + `kaizer_daily.json`)
