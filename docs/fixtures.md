# 测试账单来源

仓库中八份测试文件对应 [deb-sig/double-entry-generator v2.16.0](https://github.com/deb-sig/double-entry-generator/tree/v2.16.0/example)，适用上游 [Apache License 2.0](LICENSE-double-entry-generator.txt)。归属仅限这些测试资料。公开示例不能证明文件来自同一个账户，更不能标注两条来源为同一笔消费。仓库未提供能证明最初下载者身份的记录。

| 本地文件 | 上游 | 核对结果 |
|---|---|---|
| example-alipay-records.csv | [alipay/example-alipay-records.csv](https://raw.githubusercontent.com/deb-sig/double-entry-generator/v2.16.0/example/alipay/example-alipay-records.csv) | 上游 gb18030，本地 utf-8-sig，解码后文本一致 |
| example-cmb-credit-records.csv | [cmb/credit/example-cmb-records.csv](https://raw.githubusercontent.com/deb-sig/double-entry-generator/v2.16.0/example/cmb/credit/example-cmb-records.csv) | 字节一致 |
| example-cmb-debit-records.csv | [cmb/debit/example-cmb-records.csv](https://raw.githubusercontent.com/deb-sig/double-entry-generator/v2.16.0/example/cmb/debit/example-cmb-records.csv) | 字节一致 |
| example-icbc-credit-records.csv | [icbc/credit/example-icbc-credit-records.csv](https://raw.githubusercontent.com/deb-sig/double-entry-generator/v2.16.0/example/icbc/credit/example-icbc-credit-records.csv) | 字节一致 |
| example-icbc-debit-v1-records.csv | [icbc/debit-v1/example-icbc-debit-v1-records.csv](https://raw.githubusercontent.com/deb-sig/double-entry-generator/v2.16.0/example/icbc/debit-v1/example-icbc-debit-v1-records.csv) | 字节一致 |
| example-icbc-debit-v2-records.csv | [icbc/debit-v2/example-icbc-debit-v2-records.csv](https://raw.githubusercontent.com/deb-sig/double-entry-generator/v2.16.0/example/icbc/debit-v2/example-icbc-debit-v2-records.csv) | 字节一致 |
| example-wechat-records.csv | [wechat/example-wechat-records.csv](https://raw.githubusercontent.com/deb-sig/double-entry-generator/v2.16.0/example/wechat/example-wechat-records.csv) | 字节一致 |
| example-wechat-records.xlsx | [wechat/example-wechat-records.xlsx](https://raw.githubusercontent.com/deb-sig/double-entry-generator/v2.16.0/example/wechat/example-wechat-records.xlsx) | 字节一致 |

招行文件为区分两种账户已重命名。支付宝文件存在编码转换。使用这些数据的加密 ZIP 包、构造的文本、虚拟事件和故障注入均属于程序测试。通知解析规则的示例未获得逐条真实来源证明。
