// Follows pywemo's DeviceDescription.dict_from_xml
// (pywemo/ouimeaux_device/api/xsd_types.py, MIT, https://github.com/pywemo/pywemo).
package com.jjrpf.tendril.wemo

data class ServiceInfo(
    /** e.g. `urn:Belkin:service:basicevent:1`. */
    val serviceType: String,
    val controlUrl: String,
) {
    /** The short name pywemo uses, e.g. `basicevent`. */
    val name: String get() = serviceType.split(":").getOrElse(3) { serviceType }
}

/** A device's setup.xml. */
data class DeviceDescription(
    val friendlyName: String,
    val udn: String,
    val serialNumber: String,
    val mac: String,
    val modelName: String,
    val modelDescription: String,
    val deviceType: String,
    val firmwareVersion: String,
    /**
     * The `<device>` children with simple text, by local name: the standard ones and the
     * non-standard ones such as `rtos`, `iot`, `new_algo` or `binaryOption` that choose the
     * password encryption ([WifiCrypto.detectMethod]). pywemo calls these `_config_any`.
     */
    val config: Map<String, String>,
    val services: List<ServiceInfo>,
) {
    fun service(name: String): ServiceInfo? = services.firstOrNull { it.name == name }

    /** The binary state setup.xml reports, when it does (0 off, 1 on). */
    val binaryState: Int? get() = config["binaryState"]?.substringBefore('|')?.toIntOrNull()

    companion object {
        const val BELKIN = "Belkin International Inc."

        /** Parses setup.xml; throws [WemoException] if it is not a Belkin device's. */
        fun parse(xml: String): DeviceDescription {
            val root = try {
                Xml.parse(xml)
            } catch (e: Exception) {
                throw WemoException("setup.xml is not XML", e)
            }
            val device = root.child("device") ?: throw WemoException("setup.xml has no device element")
            val manufacturer = device.childText("manufacturer")
            if (manufacturer != BELKIN) throw WemoException("Not a Wemo device (manufacturer: $manufacturer)")
            val config = LinkedHashMap<String, String>()
            for (e in device.children()) {
                if (e.children().isNotEmpty()) continue
                val text = e.textContent?.trim().orEmpty()
                if (text.isNotEmpty()) config[e.localNameOrName] = text
            }
            val services = device.child("serviceList")?.children().orEmpty()
                .filter { it.localNameOrName == "service" }
                .mapNotNull { s ->
                    val type = s.childText("serviceType") ?: return@mapNotNull null
                    val control = s.childText("controlURL") ?: return@mapNotNull null
                    ServiceInfo(type, control)
                }
            return DeviceDescription(
                friendlyName = device.childText("friendlyName").orEmpty(),
                udn = device.childText("UDN").orEmpty(),
                serialNumber = device.childText("serialNumber").orEmpty(),
                mac = device.childText("macAddress").orEmpty(),
                modelName = device.childText("modelName").orEmpty(),
                modelDescription = device.childText("modelDescription").orEmpty(),
                deviceType = device.childText("deviceType").orEmpty(),
                firmwareVersion = config["firmwareVersion"].orEmpty(),
                config = config,
                services = services,
            )
        }
    }
}
