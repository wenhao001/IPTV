package tv.flowlight.android

import java.time.ZoneId
import java.time.Instant

fun main(){
    val now = Instant.parse("2027-01-01T15:00:00Z").toEpochMilli()
    val zone = ZoneId.of("Asia/Shanghai")
    fun date(s:String,status:String="Active") = Expiry.parse(s,status,zone).label(now,zone)
    check(date((now/1000).toString()) == "已过期  2027-01-01")
    check(date((now+3600000).toString()) == "剩 1 天  2027-01-02")
    check(date("2027-01-01") == "今天到期  2027-01-01")
    check(date("2027-01-08 14:00:00").startsWith("剩 7 天"))
    check(date("2027-01-09T10:00:00Z") == "到期  2027-01-09")
    check(date("0","Expired") == "已过期 · 日期未知")
    for(s in listOf("", "null","0","bad")) check(date(s) == "到期日未提供")
    val unknown = Expiry.parse("null", "Active", zone)
    val boundary = Expiry(now, false)
    val renewed = Expiry(now+86400000, false)
    val serverExpired = Expiry.parse("0","Expired",zone)
    check(!boundary.isExpired(now-1) && boundary.isExpired(now))
    check(!unknown.isExpired(now) && !renewed.isExpired(now))
    check(serverExpired.isExpired(now))
    val accounts = listOf(boundary, unknown, serverExpired, renewed)
    check(accounts.filterNot { it.isExpired(now) } == listOf(unknown, renewed))
    check(accounts.size == 4)
    println("Expiry and visibility checks passed")
}
