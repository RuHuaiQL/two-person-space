import re
from dataclasses import dataclass
from datetime import datetime

from app.schemas import MAX_BIGINT, Direction, ParseStatus

# Currency signs are optional after a recognized movement phrase. A sign
# indicates a debit or credit in bank messages, while the stored amount is positive.
MONEY = r"(?:人民币|RMB|CNY)?\s*(?:[¥￥]\s*)?[+\-−]?\s*(?P<amount>(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\.[0-9]{1,2})?)(?![0-9.]|,[0-9])"
MONEY_AFTER = r"\s*(?:金额\s*)?(?:为\s*)?[:：]?\s*" + MONEY
BALANCE = re.compile(r"(?:[，,。;；\s]|^)(?:(?:您(?:的)?|账户|当前|可用|活期|剩余)\s*)*余额(?:\s|[为:：¥￥\d]|$)")
TRANSFER = r"信用卡还款|花呗还款|零钱提现|余额宝转入|余额宝转出|余额提现"


@dataclass(frozen=True, slots=True)
class Movement:
    amount_cents: int
    direction: Direction
    merchant: str | None = None
    account_name: str | None = None
    card_last4: str | None = None
    category_hint: str | None = None


@dataclass(frozen=True, slots=True)
class ParsedTransaction:
    amount_cents: int
    direction: Direction
    merchant: str | None
    account_name: str | None
    card_last4: str | None
    occurred_at: datetime
    category_hint: str | None


@dataclass(frozen=True, slots=True)
class ParseResult:
    channel: str | None
    status: ParseStatus
    transaction: ParsedTransaction | None = None
    error: str | None = None


def cents(match: re.Match[str]) -> int | None:
    whole, _, fraction = match["amount"].replace(",", "").partition(".")
    whole = whole.lstrip("0") or "0"
    if len(whole) > 17:
        return None
    amount = int(whole) * 100 + int(fraction.ljust(2, "0"))
    return amount if 0 < amount <= MAX_BIGINT else None


def movement_text(message: str) -> str:
    balance = BALANCE.search(message)
    return message[:balance.start()] if balance else message


def parse_wallet(message: str, expense: str, income: str, account: str) -> Movement | None:
    message = movement_text(message)
    transfer = re.search(TRANSFER, message)
    if transfer:
        suffix = message[transfer.end():]
        match = re.match(r"\s*(?:(?:成功|完成)\s*[,，:：]?\s*)?(?:(?:已支付|已还款|支付)\s*)?" + MONEY_AFTER, suffix)
        if match is None:
            match = re.search(r"(?:已支付|已还款|还款金额|提现金额|转入金额|转出金额)" + MONEY_AFTER, suffix)
        if match and (amount := cents(match)) is not None:
            return Movement(amount, "transfer", account_name=account, category_hint="转账还款")
        return None

    payee = re.search(r"向\s*(?P<merchant>[^,，。!?！？；;\n]{1,120}?)\s*(?:付款|支付)" + MONEY_AFTER, message)
    details = re.search(r"(?:商户(?:名[称稱])?|收款方|收款人)\s*[:：]\s*([^,，。!?！？；;\n]{1,120})", message)
    income_match = re.search(r"(?:" + income + r")" + MONEY_AFTER, message)
    expense_match = payee or re.search(r"(?:" + expense + r")" + MONEY_AFTER, message)
    if income_match and (not expense_match or income_match.start() < expense_match.start()):
        amount = cents(income_match)
        return Movement(amount, "income", account_name=account) if amount is not None else None
    if expense_match and (amount := cents(expense_match)) is not None:
        merchant = payee["merchant"].strip() if payee else details[1].strip() if details else None
        return Movement(amount, "expense", merchant=merchant or None, account_name=account)
    return None
