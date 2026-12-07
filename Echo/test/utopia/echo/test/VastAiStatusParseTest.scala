package utopia.echo.test

import utopia.bunnymunch.jawn.JsonBunny
import utopia.echo.model.vastai.instance.InstanceStatus
import utopia.flow.parse.json.JsonParser

/**
 *
 * @author Mikko Hilpinen
 * @since 07.12.2026, v
 */
object VastAiStatusParseTest extends App
{
	private implicit val jsonParser: JsonParser = JsonBunny
	
	private val stateJson1 = "{\n      \"id\": 64530616,\n      \"label\": \"Contact-Fox-API\",\n      \"actual_status\": \"loading\",\n      \"cur_state\": \"running\",\n      \"intended_status\": \"running\",\n      \"next_state\": \"running\",\n      \"status_msg\": \"422f2648ab26: Pull complete\\n\",\n      \"gpu_name\": \"RTX 3090\",\n      \"geolocation\": \"Switzerland, CH\",\n      \"dph_total\": 0.23185185185185186,\n      \"start_date\": 1796627209.8705037,\n      \"machine_id\": 140159\n    }"
	private val stateJson2 = "{\n      \"id\": 64530616,\n      \"label\": \"Contact-Fox-API\",\n      \"actual_status\": \"running\",\n      \"cur_state\": \"running\",\n      \"intended_status\": \"running\",\n      \"next_state\": \"running\",\n      \"status_msg\": \"success, running 777tan/vllm-qwen3.5-9b_vllm0.32.0-cu130-20261120-r3/ssh\",\n      \"gpu_name\": \"RTX 3090\",\n      \"geolocation\": \"Switzerland, CH\",\n      \"dph_total\": 0.23185185185185186,\n      \"start_date\": 1796627209.8705037,\n      \"machine_id\": 140159\n    }"
	
	println(InstanceStatus.fromJson(stateJson1).get)
	println(InstanceStatus.fromJson(stateJson2).get)
}
