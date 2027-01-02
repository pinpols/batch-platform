#!/usr/bin/env python3
# 用途：验证 scripts/ci/check-mybatis-foreach-guard.py 的正反例守卫行为。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_check_mybatis_foreach_guard.py。
"""验证 MyBatis <foreach> 集合参数防裸用守卫的正反例与豁免规则。"""

from __future__ import annotations

import importlib.util
import sys
import tempfile
import unittest
from pathlib import Path


SCRIPT_PATH = Path(__file__).resolve().parents[1] / "check-mybatis-foreach-guard.py"


def load_module():
    spec = importlib.util.spec_from_file_location("check_mybatis_foreach_guard", SCRIPT_PATH)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


class CheckMybatisForeachGuardTest(unittest.TestCase):
    def setUp(self) -> None:
        self.mod = load_module()
        self.common_refs = {
            "io.github.pinpols.batch.common.mapper.CommonFragments.requireIds",
            "io.github.pinpols.batch.common.mapper.CommonFragments.requireStatuses",
        }

    def _check_xml(self, xml: str) -> list[str]:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            mapper = root / "batch-demo/src/main/resources/mapper/DemoMapper.xml"
            mapper.parent.mkdir(parents=True, exist_ok=True)
            mapper.write_text(xml, encoding="utf-8")
            return self.mod.check_mapper_file(mapper, root, self.common_refs)

    def test_bare_foreach_is_blocked(self) -> None:
        xml = """<?xml version="1.0" encoding="UTF-8"?>
<mapper namespace="demo.DemoMapper">
  <select id="findByIds">
    SELECT * FROM t WHERE id IN
    <foreach collection="ids" item="id" open="(" separator="," close=")">
      #{id}
    </foreach>
  </select>
</mapper>
"""
        violations = self._check_xml(xml)
        self.assertEqual(len(violations), 1)
        self.assertIn("[findByIds]", violations[0])
        self.assertIn('bare <foreach collection="ids">', violations[0])

    def test_if_and_choose_wrapped_foreach_are_allowed(self) -> None:
        xml = """<?xml version="1.0" encoding="UTF-8"?>
<mapper namespace="demo.DemoMapper">
  <select id="optionalFilter">
    SELECT * FROM t WHERE tenant_id = #{tenantId}
    <if test="statuses != null and statuses.size() &gt; 0">
      AND status IN
      <foreach collection="statuses" item="s" open="(" separator="," close=")">#{s}</foreach>
    </if>
  </select>
  <select id="chooseFilter">
    SELECT * FROM t WHERE tenant_id = #{tenantId}
    <choose>
      <when test="_hasIds">
        AND id IN
        <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
      </when>
      <otherwise>AND FALSE</otherwise>
    </choose>
  </select>
</mapper>
"""
        self.assertEqual(self._check_xml(xml), [])

    def test_direct_common_and_local_guard_fragments_are_allowed(self) -> None:
        xml = """<?xml version="1.0" encoding="UTF-8"?>
<mapper namespace="demo.DemoMapper">
  <sql id="requireInstanceIds">
    <bind name="_guardInstanceIds"
          value="@io.github.pinpols.batch.common.mybatis.MapperCollectionGuard@requireNonEmpty(instanceIds, 'instanceIds')"/>
  </sql>
  <insert id="directGuard">
    <bind name="_guard"
          value="@io.github.pinpols.batch.common.mybatis.MapperCollectionGuard@requireNonEmptyObjects(fires, 'fires')"/>
    INSERT INTO t VALUES
    <foreach collection="fires" item="f" separator=",">(#{f})</foreach>
  </insert>
  <update id="commonGuard">
    <include refid="io.github.pinpols.batch.common.mapper.CommonFragments.requireIds"/>
    UPDATE t SET x = 1 WHERE id IN
    <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
  </update>
  <delete id="localGuard">
    <include refid="requireInstanceIds"/>
    DELETE FROM t WHERE instance_id IN
    <foreach collection="instanceIds" item="id" open="(" separator="," close=")">#{id}</foreach>
  </delete>
</mapper>
"""
        self.assertEqual(self._check_xml(xml), [])

    def test_valid_exemption_comment_allowed_and_empty_reason_blocked(self) -> None:
        valid_xml = """<?xml version="1.0" encoding="UTF-8"?>
<mapper namespace="demo.DemoMapper">
  <!-- foreach-guard-ok: bounded internal static list -->
  <select id="withStatementExemption">
    SELECT * FROM t WHERE id IN
    <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
  </select>
  <select id="withInlineExemption">
    SELECT * FROM t WHERE id IN
    <!-- foreach-guard-ok: verified non-empty caller -->
    <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
  </select>
</mapper>
"""
        self.assertEqual(self._check_xml(valid_xml), [])

        empty_reason_xml = """<?xml version="1.0" encoding="UTF-8"?>
<mapper namespace="demo.DemoMapper">
  <!-- foreach-guard-ok:   -->
  <select id="emptyReason">
    SELECT * FROM t WHERE id IN
    <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
  </select>
  <!-- foreach-guard-ok: ok -->
  <select id="tooShortReason">
    SELECT * FROM t WHERE id IN
    <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
  </select>
</mapper>
"""
        violations = self._check_xml(empty_reason_xml)
        self.assertEqual(len(violations), 2)
        self.assertIn("[emptyReason]", violations[0])
        self.assertIn("[tooShortReason]", violations[1])


if __name__ == "__main__":
    unittest.main()
