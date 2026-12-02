package com.bintianqi.owndroid.royall.feature.provisioning

class ProvisioningParams(
    val imei: String?, val serial: String?, val modes: List<Int>
)

class ProvisioningOptions(
    val skipEncryption: Boolean
)
