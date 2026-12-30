# 用途：校验 SIM 导出场景中 OSS（AWS CLI list-objects-v2）JSON 列表的记录。
# 用法：由 SIM 文件对账入口导入 oss_listing 模块并调用其公共函数。
"""核对基线 SIM 导出使用的 AWS CLI s3api list-objects-v2 --output json 列表记录。"""

import json
import sys


def summarize_listing(payload: str) -> tuple[int, int]:
    """返回对象总数与零字节对象数，排除目录键和 .keep 条目。"""
    stripped = payload.strip()
    if not stripped:
        return 0, 0
    try:
        document = json.loads(stripped)
    except json.JSONDecodeError as error:
        raise ValueError(f"invalid OSS JSON listing: {error.msg}") from error
    if not isinstance(document, dict):
        raise ValueError("OSS JSON listing must be an object")
    contents = document.get("Contents")
    if contents is None:
        return 0, 0
    if not isinstance(contents, list):
        raise ValueError("OSS JSON listing Contents must be a list")

    object_count = 0
    zero_byte_count = 0
    for index, entry in enumerate(contents, start=1):
        if not isinstance(entry, dict):
            raise ValueError(f"OSS object record at index {index} must be an object")
        key = entry.get("Key")
        size = entry.get("Size")
        if not isinstance(key, str) or not key:
            raise ValueError(f"OSS object record at index {index} has no object key")
        if key.endswith("/") or key.endswith(".keep"):
            continue
        if isinstance(size, bool) or not isinstance(size, int) or size < 0:
            raise ValueError(f"OSS object record at index {index} has invalid size")
        object_count += 1
        if size == 0:
            zero_byte_count += 1
    return object_count, zero_byte_count


if __name__ == "__main__":
    try:
        objects, empty = summarize_listing(sys.stdin.read())
    except ValueError as error:
        print(error, file=sys.stderr)
        raise SystemExit(2)
    print(f"{objects}\t{empty}")
