package com.example.cryptoapp.Utils

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/** Common units: convert to each category's base unit, then to the destination unit. */
object UnitConverterEngine {
    data class UnitDef(val name: String, val toBase: (Double) -> Double, val fromBase: (Double) -> Double)
    data class Category(val name: String, val units: List<UnitDef>)

    private fun linear(name: String, factor: Double) = UnitDef(name, { it * factor }, { it / factor })

    val categories: List<Category> get() = listOf(
        Category(L10n.textOr(R.string.l10n_length, "Length"), listOf(linear(L10n.textOr(R.string.l10n_millimeter_mm, "Millimeter (mm)"), .001), linear(L10n.textOr(R.string.l10n_centimeter_cm, "Centimeter (cm)"), .01), linear(L10n.textOr(R.string.l10n_meter_m, "Meter (m)"), 1.0), linear(L10n.textOr(R.string.l10n_kilometer_km, "Kilometer (km)"), 1000.0), linear(L10n.textOr(R.string.l10n_inch_in, "Inch (in)"), .0254), linear(L10n.textOr(R.string.l10n_foot_ft, "Foot (ft)"), .3048), linear(L10n.textOr(R.string.l10n_mile_mi, "Mile (mi)"), 1609.344))),
        Category(L10n.textOr(R.string.l10n_mass, "Mass"), listOf(linear(L10n.textOr(R.string.l10n_gram_g, "Gram (g)"), .001), linear(L10n.textOr(R.string.l10n_kilogram_kg, "Kilogram (kg)"), 1.0), linear(L10n.textOr(R.string.l10n_metric_ton_t, "Metric ton (t)"), 1000.0), linear(L10n.textOr(R.string.l10n_ounce_oz, "Ounce (oz)"), .028349523125), linear(L10n.textOr(R.string.l10n_pound_lb, "Pound (lb)"), .45359237))),
        Category(L10n.textOr(R.string.l10n_temperature, "Temperature"), listOf(
            UnitDef(L10n.textOr(R.string.l10n_celsius_c, "Celsius (°C)"), { it }, { it }),
            UnitDef(L10n.textOr(R.string.l10n_fahrenheit_f, "Fahrenheit (°F)"), { (it - 32) * 5 / 9 }, { it * 9 / 5 + 32 }),
            UnitDef(L10n.textOr(R.string.l10n_kelvin_k, "Kelvin (K)"), { it - 273.15 }, { it + 273.15 })
        )),
        Category(L10n.textOr(R.string.l10n_data_capacity, "Data capacity"), listOf(linear(L10n.textOr(R.string.l10n_byte_b, "Byte (B)"), 1.0), linear("KB", 1024.0), linear("MB", 1024.0 * 1024), linear("GB", 1024.0 * 1024 * 1024), linear("TB", 1024.0 * 1024 * 1024 * 1024))),
        Category(L10n.textOr(R.string.l10n_speed, "Speed"), listOf(linear(L10n.textOr(R.string.l10n_meters_per_second_m_s, "Meters per second (m/s)"), 1.0), linear(L10n.textOr(R.string.l10n_kilometers_per_hour_km_h, "Kilometers per hour (km/h)"), 1 / 3.6), linear(L10n.textOr(R.string.l10n_miles_per_hour_mph, "Miles per hour (mph)"), .44704), linear(L10n.textOr(R.string.l10n_knot_kn, "Knot (kn)"), .514444))),
        Category(L10n.textOr(R.string.l10n_area, "Area"), listOf(linear(L10n.textOr(R.string.l10n_square_meter_m, "Square meter (m²)"), 1.0), linear(L10n.textOr(R.string.l10n_square_kilometer_km, "Square kilometer (km²)"), 1_000_000.0), linear(L10n.textOr(R.string.l10n_hectare_ha, "Hectare (ha)"), 10_000.0), linear(L10n.textOr(R.string.l10n_square_foot_ft, "Square foot (ft²)"), .09290304), linear(L10n.textOr(R.string.l10n_acre_acre, "Acre (acre)"), 4046.8564224)))
    )

    fun convert(categoryIndex: Int, fromIndex: Int, toIndex: Int, value: Double): String {
        val category = categories[categoryIndex]
        val base = category.units[fromIndex].toBase(value)
        val result = category.units[toIndex].fromBase(base)
        require(result.isFinite()) { L10n.textOr(R.string.l10n_value_outside_supported_range, "Value outside supported range") }
        return DecimalFormat("0.############", DecimalFormatSymbols(Locale.ROOT)).format(result)
    }
}
