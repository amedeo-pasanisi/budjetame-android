package com.budjetame.android.data.api

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class ApiErrorMappingTest {

    private fun httpException(status: Int, body: String): HttpException =
        HttpException(Response.error<Any>(status, body.toResponseBody("application/json".toMediaType())))

    /** A non-2xx raw-body response, the shape a non-JSON endpoint (the
     * export's .xlsx) returns through Retrofit: mapped by the repository
     * with the same detail parsing as the HttpException mapping. */
    private fun rawResponse(status: Int, body: String): retrofit2.Response<*> =
        Response.error<Any>(status, body.toResponseBody("application/json".toMediaType()))

    @Test
    fun `a string detail becomes the exception detail`() {
        val error = httpException(422, """{"detail":"Unknown wallet 'X'"}""").toApiException()
        assertEquals(422, error.status)
        assertEquals("Unknown wallet 'X'", error.detail)
        assertEquals("Unknown wallet 'X'", error.message)
    }

    @Test
    fun `a structured detail contributes its message field`() {
        val error = httpException(
            409,
            """{"detail":{"message":"Name already taken","target_id":1,"transaction_count":3}}""",
        ).toApiException()
        assertEquals(409, error.status)
        assertEquals("Name already taken", error.detail)
    }

    @Test
    fun `a structured detail stays readable as an object for typed conflicts`() {
        // The category merge conflict (ADR-0007 in the web repo): the
        // repository reads the raw fields off the same parsed body the
        // message came from, without a second (exhausted) read.
        val error = httpException(
            409,
            """{"detail":{"message":"Name already taken","target_id":7,"transaction_count":12}}""",
        ).toApiException()
        assertEquals(7, error.detailObject?.get("target_id")?.toString()?.toInt())
        assertEquals(12, error.detailObject?.get("transaction_count")?.toString()?.toInt())
    }

    @Test
    fun `a string detail carries no structured object`() {
        val error = httpException(409, """{"detail":"Name already taken"}""").toApiException()
        assertNull(error.detailObject)
    }

    @Test
    fun `a non-JSON body falls back to a generic message`() {
        val error = httpException(500, "<html>gateway error</html>").toApiException()
        assertEquals(500, error.status)
        assertNull(error.detail)
        assertTrue(error.message!!.contains("500"))
    }

    @Test
    fun `a raw-body response maps like an HttpException`() {
        val error = rawResponse(422, """{"detail":"Unknown wallet 'X'"}""").toApiException()
        assertEquals(422, error.status)
        assertEquals("Unknown wallet 'X'", error.detail)
        assertEquals("Unknown wallet 'X'", error.message)
    }

    @Test
    fun `a coded rule error keeps its code and params beside the detail`() {
        // web #152: a refused rule answers {"detail", "code", "params"}.
        val error = httpException(
            422,
            """{"detail":"The Shares must sum exactly to the amount","code":"shared_expense.shares_sum",""" +
                """"params":{"sum":"9.00","amount":"10.00"}}""",
        ).toApiException()
        assertEquals("The Shares must sum exactly to the amount", error.detail)
        assertEquals("shared_expense.shares_sum", error.code)
        assertEquals(mapOf("sum" to "9.00", "amount" to "10.00"), error.params)
    }

    @Test
    fun `a raw-body response keeps the code too`() {
        val error = rawResponse(422, """{"detail":"Frozen Wallets are read-only","code":"wallet.frozen","params":{}}""")
            .toApiException()
        assertEquals("wallet.frozen", error.code)
        assertEquals(emptyMap<String, String>(), error.params)
    }

    @Test
    fun `an error without a code has none`() {
        val plain = httpException(422, """{"detail":"Unknown wallet 'X'"}""").toApiException()
        assertNull(plain.code)
        assertEquals(emptyMap<String, String>(), plain.params)
        // A schema 422: list detail, no code.
        val schema = httpException(422, """{"detail":[{"loc":["body","amount"],"msg":"field required"}]}""")
            .toApiException()
        assertNull(schema.code)
        assertNull(schema.detail)
    }

    @Test
    fun `a raw-body response without a detail falls back to a generic message`() {
        val error = rawResponse(500, "<html>gateway error</html>").toApiException()
        assertEquals(500, error.status)
        assertNull(error.detail)
        assertTrue(error.message!!.contains("500"))
    }
}
