#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Android 多渠道打包脚本（兼容 V1 / V2 / V3 / V3.1 全签名方案 & 16KB Page Size）

原理说明：
1. 若源 APK 包含 APK Signing Block（V2 / V3 / V3.1 签名）：
   向 APK Signing Block 中无损注入 ID=0x71777777 的 UTF-8 JSON 渠道块，
   并自动重算 ID=0x42726577 (Verity Padding Block) 保持 4096 字节对齐。
   不触碰任何 ZIP Entry 与 Central Directory 内容，无需重新签名，毫秒级生成。
2. 若源 APK 仅包含传统 V1 (JAR) 签名：
   自动回退至 META-INF/channel_{channel} 空文件方案。

此脚本与 Kotlin 模块 (:channel-builder / :channel-sdk) 采用完全一致的二进制协议。
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import struct
import sys
import time
import zipfile
from pathlib import Path
from typing import Dict, List, Optional, Tuple

APK_SIG_BLOCK_MAGIC = b"APK Sig Block 42"
APK_CHANNEL_BLOCK_ID = 0x71777777
VERITY_PADDING_BLOCK_ID = 0x42726577
SIGNATURE_BLOCK_IDS = {0x7109871A, 0xF05368C0, 0x1B93AD61}

ZIP_EOCD_SIGNATURE = 0x06054B50
ZIP64_EOCD_LOCATOR_SIGNATURE = 0x07064B50
ZIP_EOCD_MIN_SIZE = 22
ZIP_MAX_COMMENT_SIZE = 65535
SIGNING_BLOCK_ALIGNMENT = 4096
V1_CHANNEL_PREFIX = "META-INF/channel_"


def find_eocd_offset(f, file_size: int) -> Optional[int]:
    if file_size < ZIP_EOCD_MIN_SIZE:
        return None
    max_comment = min(ZIP_MAX_COMMENT_SIZE, file_size - ZIP_EOCD_MIN_SIZE)
    buf_size = max_comment + ZIP_EOCD_MIN_SIZE
    buf_start = file_size - buf_size
    f.seek(buf_start)
    buf = f.read(buf_size)
    for comment_len in range(max_comment + 1):
        pos = buf_size - ZIP_EOCD_MIN_SIZE - comment_len
        sig = struct.unpack_from("<I", buf, pos)[0]
        if sig == ZIP_EOCD_SIGNATURE:
            actual_comment_len = struct.unpack_from("<H", buf, pos + 20)[0]
            if actual_comment_len == comment_len:
                return buf_start + pos
    return None


def read_signing_layout(
    apk_path: Path,
) -> Optional[Tuple[int, int, int, List[Tuple[int, bytes]]]]:
    file_size = apk_path.stat().st_size
    with apk_path.open("rb") as f:
        eocd_offset = find_eocd_offset(f, file_size)
        if eocd_offset is None:
            return None
        if eocd_offset >= 20:
            f.seek(eocd_offset - 20)
            if struct.unpack("<I", f.read(4))[0] == ZIP64_EOCD_LOCATOR_SIGNATURE:
                return None

        f.seek(eocd_offset)
        eocd = f.read(ZIP_EOCD_MIN_SIZE)
        central_dir_offset = struct.unpack_from("<I", eocd, 16)[0]
        if central_dir_offset == 0xFFFFFFFF or central_dir_offset < 32 or central_dir_offset > eocd_offset:
            return None

        f.seek(central_dir_offset - 24)
        footer = f.read(24)
        size_footer = struct.unpack_from("<Q", footer, 0)[0]
        magic = footer[8:24]
        if magic != APK_SIG_BLOCK_MAGIC or size_footer < 24:
            return None

        block_offset = central_dir_offset - size_footer - 8
        if block_offset < 0:
            return None
        f.seek(block_offset)
        size_header = struct.unpack("<Q", f.read(8))[0]
        if size_header != size_footer:
            return None

        pairs: List[Tuple[int, bytes]] = []
        pos = block_offset + 8
        end = central_dir_offset - 24
        while pos + 12 <= end:
            f.seek(pos)
            pair_len, block_id = struct.unpack("<QI", f.read(12))
            if pair_len < 4 or pos + 8 + pair_len > end:
                raise ValueError(f"损坏的 APK Signing Block: {apk_path}")
            value = f.read(pair_len - 4)
            pairs.append((block_id, value))
            pos += 8 + pair_len

        return block_offset, central_dir_offset, eocd_offset, pairs


def build_signing_block(pairs: List[Tuple[int, bytes]], payload: bytes) -> bytes:
    filtered = [
        (bid, val)
        for bid, val in pairs
        if bid not in (APK_CHANNEL_BLOCK_ID, VERITY_PADDING_BLOCK_ID)
    ]
    filtered.append((APK_CHANNEL_BLOCK_ID, payload))

    base_total = 8 + sum(12 + len(val) for _, val in filtered) + 24
    remainder = base_total % SIGNING_BLOCK_ALIGNMENT
    if remainder != 0:
        padding = SIGNING_BLOCK_ALIGNMENT - remainder
        if padding < 12:
            padding += SIGNING_BLOCK_ALIGNMENT
        filtered.append((VERITY_PADDING_BLOCK_ID, b"\x00" * (padding - 12)))

    total = 8 + sum(12 + len(val) for _, val in filtered) + 24
    if total % SIGNING_BLOCK_ALIGNMENT != 0:
        raise AssertionError(f"APK Signing Block 未对齐 4096 字节: {total}")

    size_field = total - 8
    chunks = [struct.pack("<Q", size_field)]
    for bid, val in filtered:
        chunks.append(struct.pack("<QI", len(val) + 4, bid))
        chunks.append(val)
    chunks.append(struct.pack("<Q", size_field))
    chunks.append(APK_SIG_BLOCK_MAGIC)
    return b"".join(chunks)


def encode_payload(channel: str, extra: Dict[str, str]) -> bytes:
    data: Dict[str, str] = {"channel": channel}
    for k, v in extra.items():
        if k != "channel":
            data[k] = v
    return json.dumps(data, ensure_ascii=False, separators=(",", ":")).encode("utf-8")


def write_channel(
    source_apk: Path,
    target_apk: Path,
    channel: str,
    extra: Optional[Dict[str, str]] = None,
) -> str:
    if source_apk.resolve() == target_apk.resolve():
        raise ValueError("源 APK 与目标 APK 路径不能相同")
    target_apk.parent.mkdir(parents=True, exist_ok=True)
    extra_map = extra or {}

    layout = read_signing_layout(source_apk)
    has_v2_or_newer = layout is not None and any(
        bid in SIGNATURE_BLOCK_IDS for bid, _ in layout[3]
    )

    if layout is not None and has_v2_or_newer:
        block_offset, central_dir_offset, eocd_offset, pairs = layout
        new_block = build_signing_block(pairs, encode_payload(channel, extra_map))
        new_cd_offset = block_offset + len(new_block)
        if new_cd_offset >= 0xFFFFFFFF:
            raise ValueError("APK 体积超出标准 ZIP32 偏移上限")

        with source_apk.open("rb") as src, target_apk.open("wb") as dst:
            _copy_range(src, dst, 0, block_offset)
            dst.write(new_block)
            _copy_range(src, dst, central_dir_offset, eocd_offset - central_dir_offset)
            src.seek(eocd_offset)
            eocd = bytearray(src.read())
            struct.pack_into("<I", eocd, 16, new_cd_offset)
            dst.write(eocd)
        return "V2/V3 Signing Block"

    # 兼容仅 V1 签名的旧包：写入 META-INF/channel_{channel}
    shutil.copy2(source_apk, target_apk)
    with zipfile.ZipFile(target_apk, "a", zipfile.ZIP_DEFLATED) as zf:
        zf.writestr(f"{V1_CHANNEL_PREFIX}{channel}", b"")
    return "V1 META-INF"


def read_channel(apk_path: Path) -> Optional[Tuple[str, Dict[str, str]]]:
    layout = read_signing_layout(apk_path)
    if layout is not None:
        for bid, val in layout[3]:
            if bid == APK_CHANNEL_BLOCK_ID:
                text = val.decode("utf-8").lstrip("\ufeff").strip()
                if not text:
                    return None
                if text.startswith("{") and text.endswith("}"):
                    obj = json.loads(text)
                    ch = obj.pop("channel", "")
                    if ch:
                        return str(ch), {str(k): str(v) for k, v in obj.items()}
                    return None
                return text, {}

    try:
        with zipfile.ZipFile(apk_path, "r") as zf:
            for name in zf.namelist():
                if name.startswith(V1_CHANNEL_PREFIX):
                    ch = name[len(V1_CHANNEL_PREFIX) :]
                    if ch:
                        return ch, {}
    except zipfile.BadZipFile:
        return None
    return None


def _copy_range(src, dst, start: int, length: int, buf_size: int = 65536) -> None:
    src.seek(start)
    remaining = length
    while remaining > 0:
        chunk = src.read(min(buf_size, remaining))
        if not chunk:
            raise EOFError("读取源 APK 时意外结束")
        dst.write(chunk)
        remaining -= len(chunk)


def parse_channels(channel_file: Path) -> List[Tuple[str, Dict[str, str]]]:
    specs: List[Tuple[str, Dict[str, str]]] = []
    for raw in channel_file.read_text(encoding="utf-8").splitlines():
        line = raw.lstrip("\ufeff").strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split(None, 1)
        extra: Dict[str, str] = {}
        if len(parts) > 1:
            for item in parts[1].split(","):
                if "=" in item:
                    k, v = item.split("=", 1)
                    if k.strip():
                        extra[k.strip()] = v.strip()
        specs.append((parts[0], extra))
    return specs


def list_apks(target: Path) -> List[Path]:
    if target.is_file() and target.suffix.lower() == ".apk":
        return [target]
    if target.is_dir():
        return sorted(p for p in target.iterdir() if p.is_file() and p.suffix.lower() == ".apk")
    return []


def verify_apks(target: Path) -> int:
    apks = list_apks(target)
    if not apks:
        print(f"未找到 APK 文件: {target}", file=sys.stderr)
        return 1
    failed = 0
    for apk in apks:
        res = read_channel(apk)
        expected = apk.stem.rsplit("-", 1)[1] if "-" in apk.stem else ""
        ok = res is not None and (not expected or res[0] == expected)
        if not ok:
            failed += 1
        status = "OK  " if ok else "FAIL"
        ch = res[0] if res else None
        extra = res[1] if res else {}
        print(f"{status} {apk.name}: channel={ch} extra={extra}")
    print(f"校验完成: {len(apks) - failed}/{len(apks)} 通过")
    return 0 if failed == 0 else 2


def main() -> int:
    parser = argparse.ArgumentParser(description="Android 多渠道无损打包工具 (兼容 V1/V2/V3/V3.1)")
    parser.add_argument("--input", default=".", help="输入 APK 文件或所在目录（默认当前目录）")
    parser.add_argument("--channels", default="info/channels.txt", help="渠道配置文件路径")
    parser.add_argument("--output", default=None, help="输出目录（默认 output_<apk名>/）")
    parser.add_argument("--verify", default=None, help="校验指定 APK 文件或目录中的渠道信息")
    args = parser.parse_args()

    if args.verify:
        return verify_apks(Path(args.verify))

    apks = list_apks(Path(args.input))
    if not apks:
        print(f"未找到需要打包的 APK 文件: {args.input}", file=sys.stderr)
        return 1

    channel_file = Path(args.channels)
    if not channel_file.is_file():
        print(f"渠道配置文件不存在: {channel_file}", file=sys.stderr)
        return 1

    specs = parse_channels(channel_file)
    if not specs:
        print(f"渠道配置文件为空: {channel_file}", file=sys.stderr)
        return 1

    for src_apk in apks:
        out_dir = Path(args.output) if args.output else Path(f"output_{src_apk.stem}")
        out_dir.mkdir(parents=True, exist_ok=True)
        t0 = time.perf_counter()
        print(f"源包: {src_apk} -> {out_dir}/ ({len(specs)} 个渠道)")
        for channel, extra in specs:
            target_apk = out_dir / f"{src_apk.stem}-{channel}{src_apk.suffix}"
            mode = write_channel(src_apk, target_apk, channel, extra)
            print(f"  [{mode}] {target_apk.name}")
        elapsed_ms = (time.perf_counter() - t0) * 1000
        print(f"完成，共生成 {len(specs)} 个渠道包，耗时 {elapsed_ms:.1f} ms")
    return 0


if __name__ == "__main__":
    sys.exit(main())
