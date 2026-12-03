from uuid import uuid4

import pytest

from app.schemas import RawEventCreate
from app.services.parser.engine import parse_event


@pytest.mark.parametrize(("package", "sender", "message", "direction", "amount"), [
    ("com.tencent.mm", "微信支付", "微信支付收款￥1,234.56元", "income", 123456),
    ("com.tencent.mm", "微信支付", "零钱提现18.01元", "transfer", 1801),
    ("com.eg.android.AlipayGphone", "支付宝", "余额宝转入100.05元", "transfer", 10005),
    ("com.eg.android.AlipayGphone", "支付宝", "交易成功，支出129.1元", "expense", 12910),
    ("com.eg.android.AlipayGphone", "支付宝", "花呗还款成功，已支付200元", "transfer", 20000),
    (None, "95599", "尾号5555的账户转入人民币14.05元，余额987.65元", "income", 1405),
    (None, "95533", "尾号5555的账户扣款人民币14.05元，余额987.65元", "expense", 1405),
    (None, "95555", "尾号5555的账户入帐人民币14.05元，余额987.65元", "income", 1405),
    (None, None, "【福建农村信用社】尾号5555存入人民币14.05元，余额987.65元", "income", 1405),
])
def test_additional_priority_channel_patterns(package, sender, message, direction, amount):
    result = parse_event(RawEventCreate(
        client_event_id=uuid4(), source_type="notification" if package else "sms",
        package_name=package, sender=sender, raw_text=message, captured_at="2026-11-25T09:15:10+08:00",
    ))
    assert result.status == "parsed"
    assert result.transaction.direction == direction
    assert result.transaction.amount_cents == amount
    if not package:
        assert result.transaction.card_last4 == "5555"


@pytest.mark.parametrize(("keyword", "direction"), [
    ("扣费成功", "expense"), ("扣费金额", "expense"), ("扣费", "expense"),
    ("扣款成功", "expense"), ("扣款", "expense"), ("已消费", "expense"),
    ("消费", "expense"), ("转出", "expense"), ("收款到账", "income"),
    ("转账收款", "income"), ("已入账", "income"), ("退款成功", "income"), ("退款到账", "income"),
])
@pytest.mark.parametrize(("amount_text", "cents"), [("¥8", 800), ("¥12.5", 1250), ("¥8.00", 800)])
def test_wechat_payment_v2_keywords(keyword, direction, amount_text, cents):
    result = parse_event(RawEventCreate(
        client_event_id=uuid4(), source_type="notification", package_name="com.tencent.mm",
        raw_text=f"微信支付：{keyword}：{amount_text}", captured_at="2026-11-25T09:15:10+08:00",
    ))
    assert result.status == "parsed" and result.channel == "wechat"
    assert result.transaction.direction == direction
    assert result.transaction.amount_cents == cents


@pytest.mark.parametrize(("package", "channel", "message", "direction", "cents"), [
    ("com.android.bankabc", "abc",
     "中国农业银行：您尾号为4876的农行借记卡于11月30日10:31发生一笔收入200.00元，详情请点击", "income", 20000),
    ("com.chinamworld.main", "ccb", "中国建设银行：尾号4876的账户扣款人民币14.05元", "expense", 1405),
    ("cmb.pb", "cmb", "招商银行：尾号4876的账户入账人民币18.80元", "income", 1880),
    ("com.cmbchina.ccd.pluto.cmbActivity", "cmb", "招商银行：尾号4876的账户消费18.8元", "expense", 1880),
    ("com.fjnx.mobilebank", "fjnx", "福建农信：尾号4876的账户存入100元", "income", 10000),
    ("com.yitong.fjnx.mbank", "fjnx", "福建农信：尾号4876的账户支出16.23元", "expense", 1623),
])
def test_bank_app_notifications(package, channel, message, direction, cents):
    event = RawEventCreate(
        client_event_id=uuid4(), source_type="notification", package_name=package,
        raw_text=message, captured_at="2026-11-30T10:31:00+08:00",
    )
    result = parse_event(event)
    assert result.status == "parsed" and result.channel == channel
    assert result.transaction.direction == direction
    assert result.transaction.amount_cents == cents
    assert result.transaction.card_last4 == "4876"
    assert parse_event(event.model_copy(update={"package_name": "com.example.unknown"})).status == "ignored"
    assert parse_event(event.model_copy(update={"source_type": "sms"})).status == "ignored"
