package io.github.gprot42.trupost.core.mime

import java.time.ZoneId

/** Time zones as invitations name them: the usual names, and the ones Outlook and Exchange use instead. */
internal object WindowsTimeZones {
    /** The zone called [name], or null if it isn't a name known here. */
    fun zone(name: String): ZoneId? {
        val n = name.trim().trim('"')
        // Some programs put a path in front: "/example.org/20240101/Europe/Berlin".
        return id(names[n.lowercase()] ?: n) ?: id(n.split('/').takeLast(2).joinToString("/"))
    }

    private fun id(id: String): ZoneId? = runCatching { ZoneId.of(id) }.getOrNull()

    /** From Unicode CLDR's windowsZones table, the main place for each. */
    private val names: Map<String, String> = """
        Dateline Standard Time=Etc/GMT+12
        UTC-11=Etc/GMT+11
        Hawaiian Standard Time=Pacific/Honolulu
        Aleutian Standard Time=America/Adak
        Marquesas Standard Time=Pacific/Marquesas
        Alaskan Standard Time=America/Anchorage
        UTC-09=Etc/GMT+9
        Pacific Standard Time=America/Los_Angeles
        Pacific Standard Time (Mexico)=America/Tijuana
        UTC-08=Etc/GMT+8
        Mountain Standard Time=America/Denver
        US Mountain Standard Time=America/Phoenix
        Mountain Standard Time (Mexico)=America/Mazatlan
        Yukon Standard Time=America/Whitehorse
        Central Standard Time=America/Chicago
        Central America Standard Time=America/Guatemala
        Central Standard Time (Mexico)=America/Mexico_City
        Canada Central Standard Time=America/Regina
        Easter Island Standard Time=Pacific/Easter
        Eastern Standard Time=America/New_York
        US Eastern Standard Time=America/Indianapolis
        Eastern Standard Time (Mexico)=America/Cancun
        SA Pacific Standard Time=America/Bogota
        Cuba Standard Time=America/Havana
        Haiti Standard Time=America/Port-au-Prince
        Turks And Caicos Standard Time=America/Grand_Turk
        Atlantic Standard Time=America/Halifax
        Venezuela Standard Time=America/Caracas
        SA Western Standard Time=America/La_Paz
        Pacific SA Standard Time=America/Santiago
        Central Brazilian Standard Time=America/Cuiaba
        Paraguay Standard Time=America/Asuncion
        Newfoundland Standard Time=America/St_Johns
        E. South America Standard Time=America/Sao_Paulo
        SA Eastern Standard Time=America/Cayenne
        Argentina Standard Time=America/Buenos_Aires
        Montevideo Standard Time=America/Montevideo
        Bahia Standard Time=America/Bahia
        Tocantins Standard Time=America/Araguaina
        Magallanes Standard Time=America/Punta_Arenas
        Greenland Standard Time=America/Godthab
        Saint Pierre Standard Time=America/Miquelon
        UTC-02=Etc/GMT+2
        Azores Standard Time=Atlantic/Azores
        Cape Verde Standard Time=Atlantic/Cape_Verde
        UTC=Etc/UTC
        GMT Standard Time=Europe/London
        Greenwich Standard Time=Atlantic/Reykjavik
        Morocco Standard Time=Africa/Casablanca
        Sao Tome Standard Time=Africa/Sao_Tome
        W. Europe Standard Time=Europe/Berlin
        Central Europe Standard Time=Europe/Budapest
        Romance Standard Time=Europe/Paris
        Central European Standard Time=Europe/Warsaw
        W. Central Africa Standard Time=Africa/Lagos
        GTB Standard Time=Europe/Bucharest
        E. Europe Standard Time=Europe/Chisinau
        FLE Standard Time=Europe/Kiev
        Kaliningrad Standard Time=Europe/Kaliningrad
        Egypt Standard Time=Africa/Cairo
        South Africa Standard Time=Africa/Johannesburg
        Israel Standard Time=Asia/Jerusalem
        Middle East Standard Time=Asia/Beirut
        Jordan Standard Time=Asia/Amman
        Syria Standard Time=Asia/Damascus
        West Bank Standard Time=Asia/Hebron
        Libya Standard Time=Africa/Tripoli
        Sudan Standard Time=Africa/Khartoum
        South Sudan Standard Time=Africa/Juba
        Namibia Standard Time=Africa/Windhoek
        Turkey Standard Time=Europe/Istanbul
        Arab Standard Time=Asia/Riyadh
        Arabic Standard Time=Asia/Baghdad
        Belarus Standard Time=Europe/Minsk
        Russian Standard Time=Europe/Moscow
        E. Africa Standard Time=Africa/Nairobi
        Volgograd Standard Time=Europe/Volgograd
        Iran Standard Time=Asia/Tehran
        Arabian Standard Time=Asia/Dubai
        Azerbaijan Standard Time=Asia/Baku
        Georgian Standard Time=Asia/Tbilisi
        Caucasus Standard Time=Asia/Yerevan
        Mauritius Standard Time=Indian/Mauritius
        Astrakhan Standard Time=Europe/Astrakhan
        Russia Time Zone 3=Europe/Samara
        Saratov Standard Time=Europe/Saratov
        Afghanistan Standard Time=Asia/Kabul
        West Asia Standard Time=Asia/Tashkent
        Pakistan Standard Time=Asia/Karachi
        Ekaterinburg Standard Time=Asia/Yekaterinburg
        India Standard Time=Asia/Calcutta
        Sri Lanka Standard Time=Asia/Colombo
        Nepal Standard Time=Asia/Katmandu
        Central Asia Standard Time=Asia/Bishkek
        Bangladesh Standard Time=Asia/Dhaka
        Omsk Standard Time=Asia/Omsk
        Myanmar Standard Time=Asia/Rangoon
        SE Asia Standard Time=Asia/Bangkok
        N. Central Asia Standard Time=Asia/Novosibirsk
        North Asia Standard Time=Asia/Krasnoyarsk
        Altai Standard Time=Asia/Barnaul
        Tomsk Standard Time=Asia/Tomsk
        W. Mongolia Standard Time=Asia/Hovd
        China Standard Time=Asia/Shanghai
        Singapore Standard Time=Asia/Singapore
        Taipei Standard Time=Asia/Taipei
        W. Australia Standard Time=Australia/Perth
        North Asia East Standard Time=Asia/Irkutsk
        Ulaanbaatar Standard Time=Asia/Ulaanbaatar
        Aus Central W. Standard Time=Australia/Eucla
        Tokyo Standard Time=Asia/Tokyo
        Korea Standard Time=Asia/Seoul
        North Korea Standard Time=Asia/Pyongyang
        Yakutsk Standard Time=Asia/Yakutsk
        Transbaikal Standard Time=Asia/Chita
        Cen. Australia Standard Time=Australia/Adelaide
        AUS Central Standard Time=Australia/Darwin
        AUS Eastern Standard Time=Australia/Sydney
        E. Australia Standard Time=Australia/Brisbane
        Tasmania Standard Time=Australia/Hobart
        West Pacific Standard Time=Pacific/Port_Moresby
        Vladivostok Standard Time=Asia/Vladivostok
        Lord Howe Standard Time=Australia/Lord_Howe
        Central Pacific Standard Time=Pacific/Guadalcanal
        Bougainville Standard Time=Pacific/Bougainville
        Magadan Standard Time=Asia/Magadan
        Sakhalin Standard Time=Asia/Sakhalin
        Norfolk Standard Time=Pacific/Norfolk
        Russia Time Zone 10=Asia/Srednekolymsk
        Russia Time Zone 11=Asia/Kamchatka
        New Zealand Standard Time=Pacific/Auckland
        Fiji Standard Time=Pacific/Fiji
        UTC+12=Etc/GMT-12
        Chatham Islands Standard Time=Pacific/Chatham
        UTC+13=Etc/GMT-13
        Tonga Standard Time=Pacific/Tongatapu
        Samoa Standard Time=Pacific/Apia
        Line Islands Standard Time=Pacific/Kiritimati
    """.trimIndent().lines().associate { it.substringBefore('=').lowercase() to it.substringAfter('=') }
}
