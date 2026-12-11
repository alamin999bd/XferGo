package com.xfergo.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallReceived
import androidx.compose.material.icons.filled.CallMade
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Navy = Color(0xFF071426)
private val Panel = Color(0xFF10243B)
private val Cyan = Color(0xFF35D6E8)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Cyan, background = Navy, surface = Panel, onPrimary = Navy, onBackground = Color.White, onSurface = Color.White)) {
                XferGoHome()
            }
        }
    }
}

@Composable
private fun XferGoHome() {
    Surface(Modifier.fillMaxSize(), color = Navy) {
        Column(Modifier.fillMaxSize().padding(22.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("XferGo", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text("Fast. Simple. Offline-first.", color = Color(0xFF9DB3C9))
                }
                Text("● READY", color = Cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.padding(20.dp)) {
                    Text("Share files your way", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text("Transfer between nearby devices without mobile data or internet.", color = Color(0xFFB5C6D8))
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = {}, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Cyan)) {
                            Icon(Icons.Default.CallMade, contentDescription = null); Text("  Send", color = Navy)
                        }
                        Button(onClick = {}, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF23415D))) {
                            Icon(Icons.Default.CallReceived, contentDescription = null); Text("  Receive")
                        }
                    }
                }
            }
            Text("QUICK ACCESS", color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.History, contentDescription = null, tint = Cyan)
                    Text("  Transfer history", color = Color.White)
                    Spacer(Modifier.weight(1f))
                    Text("Soon", color = Color(0xFF9DB3C9), fontSize = 12.sp)
                }
            }
            Spacer(Modifier.weight(1f))
            Text("Offline transfer foundation • More features are being built", color = Color(0xFF8198AF), fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
        }
    }
}
