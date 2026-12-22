package com.onetapmanager.app.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class ModuleGroup(
    val id: String,
    val title: String,
    val hint: String,
    val modules: List<ModuleTile>
)

data class ModuleTile(
    val route: String,
    val label: String,
    val icon: ImageVector
)

val moduleGroups = listOf(
    ModuleGroup(
        id = "know",
        title = "Know what is happening",
        hint = "Straight from your order data. Start here.",
        modules = listOf(
            ModuleTile("sales", "Sales Analytics", Icons.Filled.Star),
            ModuleTile("subcategory", "Sub-Category Analysis", Icons.Outlined.DateRange)
        )
    ),
    ModuleGroup(
        id = "run",
        title = "Run the day",
        hint = "Orders to pack, stock to reorder, products to keep tidy.",
        modules = listOf(
            ModuleTile("orders", "Orders", Icons.Filled.ShoppingCart),
            ModuleTile("products", "Product Management", Icons.Filled.List),
            ModuleTile("inventory", "Inventory Management", Icons.Outlined.ShoppingCart),
            ModuleTile("supply", "Suppliers & Orders", Icons.Outlined.Place)
        )
    ),
    ModuleGroup(
        id = "grow",
        title = "Bring in more customers",
        hint = "Your photos and words, turned into posts and your own shop.",
        modules = listOf(
            ModuleTile("brand", "Brand Management", Icons.Outlined.Face),
            ModuleTile("studio", "Product Studio", Icons.Filled.Create),
            ModuleTile("social", "Social Media", Icons.Filled.Favorite),
            ModuleTile("site", "Website Builder", Icons.Outlined.Home),
            ModuleTile("marketing", "Marketing Campaign", Icons.Filled.Email)
        )
    ),
    ModuleGroup(
        id = "deep",
        title = "Go deeper",
        hint = "Needs your customer reviews. Optional.",
        modules = listOf(
            ModuleTile("review", "Review Analytics", Icons.Filled.Info),
            ModuleTile("complaints", "Complaint Analysis", Icons.Filled.Warning),
            ModuleTile("strategy", "Position Strategy + AI", Icons.Filled.LocationOn)
        )
    )
)

@Composable
fun ModuleTiles(
    onTileClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.padding(horizontal = 16.dp)) {
        moduleGroups.forEach { group ->
            Text(
                text = group.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 20.dp, bottom = 2.dp)
            )
            Text(
                text = group.hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 10.dp)
            )

            val rows = (group.modules.size + 2) / 3
            val gridHeight = (rows * 100 + (rows - 1) * 10).dp

            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(gridHeight),
                userScrollEnabled = false
            ) {
                items(group.modules) { tile ->
                    TileCard(tile = tile, onClick = { onTileClick(tile.route) })
                }
            }
        }
    }
}

@Composable
private fun TileCard(
    tile: ModuleTile,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .padding(12.dp)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = tile.icon,
                contentDescription = tile.label,
                modifier = Modifier.size(26.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = tile.label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                maxLines = 2,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }
}
