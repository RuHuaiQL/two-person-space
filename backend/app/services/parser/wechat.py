from app.services.parser.base import Movement, parse_wallet


def parse(message: str) -> Movement | None:
    return parse_wallet(
        message,
        r"已支付|支付成功|付款成功|付款|支付|扣费成功|扣费金额|扣费|扣款成功|扣款|已消费|消费|转出",
        r"微信支付收款|收款成功|已收款|收款到账|转账收款|已入账|退款成功|退款到账|收款",
        "微信支付",
    )
