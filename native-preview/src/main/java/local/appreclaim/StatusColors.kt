package local.appreclaim

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * One rule everywhere: granted rights are green, missing rights are red.
 * These are deliberate instead of theme colours so the meaning never drifts.
 */
private val GreenLight = Color(0xFF1E8E3E)
private val GreenDark = Color(0xFF74D68C)
private val RedLight = Color(0xFFC5221F)
private val RedDark = Color(0xFFF28B82)
private val GreenSurfaceLight = Color(0xFFE4F5E7)
private val GreenSurfaceDark = Color(0xFF1B3A24)
private val RedSurfaceLight = Color(0xFFFBE7E6)
private val RedSurfaceDark = Color(0xFF3C1D1C)

@Composable
fun grantedColor(): Color = if (isSystemInDarkTheme()) GreenDark else GreenLight

@Composable
fun missingColor(): Color = if (isSystemInDarkTheme()) RedDark else RedLight

@Composable
fun grantedSurface(): Color = if (isSystemInDarkTheme()) GreenSurfaceDark else GreenSurfaceLight

@Composable
fun missingSurface(): Color = if (isSystemInDarkTheme()) RedSurfaceDark else RedSurfaceLight
