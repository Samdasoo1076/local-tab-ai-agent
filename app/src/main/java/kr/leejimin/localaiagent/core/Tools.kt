package kr.leejimin.localaiagent.core

/** A tool the agent can call. [parameters] is a JSON-schema object for OpenAI function calling. */
data class ToolDef(
    val name: String,
    val description: String,
    val parameters: Json,
    val run: (Json) -> String,
)

interface ToolBox {
    val defs: List<ToolDef>
    fun execute(name: String, arguments: Json): String

    fun openAiTools(): List<Json> = defs.map { def ->
        Json.obj(
            "type" to Json.of("function"),
            "function" to Json.obj(
                "name" to Json.of(def.name),
                "description" to Json.of(def.description),
                "parameters" to def.parameters,
            ),
        )
    }
}

object EmptyToolBox : ToolBox {
    override val defs: List<ToolDef> = emptyList()
    override fun execute(name: String, arguments: Json): String = "도구 '$name'을 쓸 수 없습니다."
}

/** Convenience builder for JSON-schema parameter objects. */
object Schema {
    fun objectOf(
        properties: Map<String, Json>,
        required: List<String> = emptyList(),
        description: String? = null,
    ): Json {
        val fields = LinkedHashMap<String, Json>()
        fields["type"] = Json.of("object")
        description?.let { fields["description"] = Json.of(it) }
        fields["properties"] = Json.obj(properties)
        if (required.isNotEmpty()) fields["required"] = Json.arr(required.map { Json.of(it) })
        return Json.obj(fields)
    }

    fun string(description: String) = Json.obj(
        "type" to Json.of("string"),
        "description" to Json.of(description),
    )

    fun integer(description: String, minimum: Int? = null, maximum: Int? = null): Json {
        val fields = linkedMapOf<String, Json>(
            "type" to Json.of("integer"),
            "description" to Json.of(description),
        )
        minimum?.let { fields["minimum"] = Json.of(it) }
        maximum?.let { fields["maximum"] = Json.of(it) }
        return Json.obj(fields)
    }
}
