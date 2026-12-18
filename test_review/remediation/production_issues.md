# 生产路径疑点

尚无经运行证实的生产缺陷。TaskSpec.ofAction 对异常的处理是已记录的 API 语义，不能将其 Future 完成作为业务成功证据。Config.createDatabase 按配置映射遍历，不承诺按插入次序建库。两者均先在测试侧修正。

- U122 待确认。JsonReader.skipVar 对截断输入返回虚拟闭合符，parseArray0 仍会递增 pos。以字符串 [1 为例，物理长度 2，pos 可能达到 3。需确认 end、next 与对外游标的契约，暂未认定为生产缺陷。
- B035/M7 待确认。GenModule 生成 extends 时使用 Class.getName，嵌套类名包含 $。原试编译用例将其作为不可编译产物的负例。若未来支持嵌套模块，应替换负例，保留失败时不落盘的保证。
