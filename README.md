# Aedix

A clean-room, client-side **Minecraft 26.3 (Fabric / Java 25)** architectural collaboration mod with an embedded **Streamable HTTP MCP Server**.

Aedix lets external AI agents inspect terrain and existing structures, design layered voxel builds with transactional preview/commit semantics, verify structural rules and multi-angle textured previews, display in-world translucent holograms, export/import `.litematic` schematics, and apply rate-limited builds with rollback.

## Features

- **Embedded MCP Server (`127.0.0.1:25575/mcp`)**: Zero-dependency JDK 25 virtual-thread Streamable HTTP JSON-RPC 2.0 server with optional Bearer token authentication (`/aedix mcp token`). Includes a zero-dependency stdio bridge at `scripts/aedix_mcp_bridge.py`.
- **Site & 3D World Perception**: Vegetation-filtered terrain sampling with semantic site analysis (recommended floor Y, flat patches, man-made structure detection, cliffs, overhangs, ASCII map) and 3D world block scanning (`surface_only` & lossless `cuboids` compression).
- **Transactional Voxel Scene**: Multi-layer editing (`preview_voxel_ops` → `commit_preview` / `discard_preview`), optimistic `revision` guards, `op_id` idempotency receipts, local write-locks, and undo/redo history.
- **Progressive Capability Domains (`domain_describe` / `domain_call`)**:
  - `script`: Zero-dependency sandboxed procedural building language with loops, functions, curves, terrain-adaptive primitives (`setOnGround`, `foundation`, `gradePad`, `groundPath`), and architectural primitives (`ellipsoid`, `roof`, `replaceBox`, `weather`).
  - `geometry`: Atomic layer/scene transforms (translate, rotate, mirror with block-state orientation updates) and automatic block connection fixing (stairs, fences, walls, panes, doors).
  - `palette`: OKLab perceptual gradients, block-family lookups, theme presets, and survival material bills with shulker-box totals.
  - `lint`: Headless architectural checks (support, water foundations, doorway/stair headroom, walkability, terrain fit, double-door hinges).
- **In-World Hologram & Offscreen 3D Preview**: Litematica-style translucent in-world hologram (`/aedix holo`), interactive 3D preview stage (`/aedix preview`), and multimodal `capture_preview` (textured, clay, diff, slope heatmap, eye-level & contact sheets).
- **Schematics & Rate-Limited World Execution**: Clean-room `.litematic` export/import, bottom-up coalesced `/fill`/`/setblock` builder with multiplayer-safe pacing and rollback snapshots, plus direct bulk box filling (`fill_world_box` / `/aedix fillbox`).

## Requirements

- **Minecraft**: `26.3`
- **Mod Loader**: Fabric Loader `>=0.20.1` + Fabric API
- **Java**: `25`

## Building

```bash
./gradlew test
./gradlew build
```

The built mod JAR is written to `build/libs/aedix-<version>.jar`.

## Connecting an MCP Client

### Streamable HTTP (Direct)

```json
{
  "mcpServers": {
    "aedix": {
      "url": "http://127.0.0.1:25575/mcp"
    }
  }
}
```

### Stdio Bridge (for stdio-only MCP clients)

```json
{
  "mcpServers": {
    "aedix": {
      "command": "python3",
      "args": ["scripts/aedix_mcp_bridge.py"]
    }
  }
}
```

## Common In-Game Commands

- `/aedix mcp start|stop|status|token|revoke` — Control embedded MCP server & optional Bearer auth
- `/aedix pos1|pos2|lock|unlock|clear|info` — Manage optional selection and local write-lock
- `/aedix origin [x y z]` / `/aedix move here|<dx dy dz>` — Set or move freeform scene anchor
- `/aedix holo on|off|toggle|alpha <v>|slice <y|below <y>|here|off>|diff <on|off>` — Control in-world hologram
- `/aedix preview` — Open interactive 3D preview stage
- `/aedix export <name>` / `/aedix import <name|world>` — Export/import `.litematic` or live world regions
- `/aedix build [rate|status|cancel|speed <cmds> [ticks]]` / `/aedix rollback [id]` — Apply or roll back builds
- `/aedix fillbox <x1> <y1> <z1> <x2> <y2> <z2> [block]` — Direct chunked `/fill` (no diff/rollback)

## Documentation

- [Architecture](docs/01-architecture.md)
- [Roadmap](docs/02-roadmap.md)
- [MCP Specification](docs/03-mcp-spec.md)
- [Architecture Decisions (ADR)](docs/04-decisions.md)

## License

MIT License — see [LICENSE](LICENSE).

> *Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.*
