package cn.whitedragon.kit

/** Executable example used by docs/quickstart.md. */
class GreetingModel : Model {
    override fun stream(turn: TurnId, prompt: String, callback: ModelCallback): Cancel {
        callback.delta(0, "[mo")
        callback.delta(1, "od:happy]你好！")
        callback.completed(2)
        return Cancel {}
    }
}
