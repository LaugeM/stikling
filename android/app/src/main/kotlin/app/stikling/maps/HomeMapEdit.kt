package app.stikling.maps

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.core.rooms.*

@Composable
internal fun HomeMapEdit(active:ActiveRecords,back:()->Unit,open:(MapLink)->Unit)=
    OpenMaps(active,"arrange-home",0,true,back){s,book->HomeArrangeView(s,book,back,open)}

@Composable
internal fun HomeArrangeView(s:MapsSession,book:MapBook,back:()->Unit,open:(MapLink)->Unit){
        if(book.rooms.none{!it.left})MapPage{Action(stringResource(R.string.back),go=back);Text(stringResource(R.string.map_home_no_rooms));if(canAddMapRoom(s.active))Action(stringResource(R.string.map_home_add_rooms)){open(MapLink.Place(null))}}
        else MapEditor(s,book,null,back){form,enabled,edit,ask->
            val visible=book.rooms.filterNot{it.left}.map{it.id}.toSet()
            val home=remember(book,form){book.home(form.positions(visible))}
            var picked by rememberSaveable{mutableStateOf(home.first().at.id)}
            val at=home.find{it.at.id==picked}?.at?:home.first().at
            MapHeading(stringResource(R.string.map_home_edit_title));Text(stringResource(R.string.map_home_edit_hint))
            MapDrawing(home.maxOf{it.box.x+it.box.width},home.maxOf{it.box.y+it.box.depth},.5,homeTiles(book,home),
                DrawingView.Angled,0,at.id,stringResource(R.string.map_home_room_to_move)){if(enabled)picked=book.items.find{i->i.id==it}?.let{i->book.room(i.at)?.id}?:it}
            Text(stringResource(R.string.map_home_room_to_move))
            for(r in home)Action(book.place(r.at.id)!!.name,enabled){picked=r.at.id}
            val p=book.place(at.id)!!
            MapHeading(p.name);Notice(stringResource(R.string.map_home_where,at.row+1,home.distinctBy{it.at.row}.size,at.column+1,home.count{it.at.row==at.row}))
            Notice(stringResource(R.string.map_home_step,at.turn*90))
            for((move,id) in listOf(RoomMove.Left to R.string.map_nudge_left,RoomMove.Right to R.string.map_nudge_right,
                RoomMove.Back to R.string.map_nudge_farther,RoomMove.Closer to R.string.map_nudge_closer,RoomMove.Turn to R.string.map_turn)){
                val next=form.move(at.id,move,visible);Action(stringResource(id),enabled&&next!=form){edit(next)}
            }
            Action(stringResource(R.string.map_home_change_size,p.name),enabled){ask{open(MapLink.Arrange(p.id))}}
        }
    }
