# 具体阻碍与后续条件

以下按原始建议和新增发现列出，含承接方。条数不代表移除的方法数。运行验证均未执行。

- 673 X072 `Zeze.Services.TestKeyExchangeErrorClose.testGarbageEncIvKeyClosesServerSideConnection` · DEFERRED。不扩展畸形密钥交换输入的探测。针对异常握手输入新增请求识别和路径探针触及受限安全工作。保留现有关闭观察。风险为无法排除无关断连。
- 674 X072 `Zeze.Services.TestKeyExchangeErrorClose.testValidCipherShortPlaintextClosesServerSideConnection` · DEFERRED。不扩展畸形密钥交换输入的探测。针对异常握手输入新增请求识别和路径探针触及受限安全工作。保留现有关闭观察。风险为无法排除无关断连。
- 675 X072 `Zeze.Services.TestKeyExchangeErrorClose.testInvalidServerIvKeyLengthClosesClientSideConnection` · DEFERRED。不扩展畸形密钥交换输入的探测。针对异常握手输入新增请求识别和路径探针触及受限安全工作。保留现有关闭观察。风险为无法排除无关断连。
- 690 X111 `Zeze.Services.TestRunReloadClassTokenAuth.testUnauthorizedRejected` · DEFERRED。不扩展动态代码执行或认证探针。请求的跨装载器执行证明涉及远程代码执行路径，超出本轮允许协助范围。保留原有授权与拒绝断言。风险为仅有HTTP状态，不能证明业务实际执行。
- 691 X111 `Zeze.Services.TestRunReloadClassTokenAuth.testAuthorizedAccepted` · DEFERRED。不扩展动态代码执行或认证探针。请求的跨装载器执行证明涉及远程代码执行路径，超出本轮允许协助范围。保留原有授权与拒绝断言。风险为仅有HTTP状态，不能证明业务实际执行。
