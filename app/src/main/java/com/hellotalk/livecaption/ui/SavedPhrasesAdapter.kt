package com.hellotalk.livecaption.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.hellotalk.livecaption.data.SavedPhrase
import com.hellotalk.livecaption.databinding.ItemSavedPhraseBinding
import java.text.SimpleDateFormat
import java.util.*

class SavedPhrasesAdapter(
    private val onDeleteClicked: (SavedPhrase) -> Unit
) : ListAdapter<SavedPhrase, SavedPhrasesAdapter.PhraseViewHolder>(DiffCallback) {

    private val dateFormat = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())

    object DiffCallback : DiffUtil.ItemCallback<SavedPhrase>() {
        override fun areItemsTheSame(oldItem: SavedPhrase, newItem: SavedPhrase): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: SavedPhrase, newItem: SavedPhrase): Boolean =
            oldItem == newItem
    }

    inner class PhraseViewHolder(private val binding: ItemSavedPhraseBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(phrase: SavedPhrase) {
            binding.tvSavedEnglish.text = phrase.englishText
            binding.tvSavedVietnamese.text = phrase.vietnameseText
            binding.tvSavedDate.text = dateFormat.format(Date(phrase.timestamp))

            binding.btnCopyPhrase.setOnClickListener {
                val clipboard = it.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = ClipData.newPlainText(
                    "HelloTalk Phrase",
                    "${phrase.englishText}\n${phrase.vietnameseText}"
                )
                clipboard.setPrimaryClip(clip)
                Toast.makeText(it.context, "Đã sao chép vào bộ nhớ tạm!", Toast.LENGTH_SHORT).show()
            }

            binding.btnDeletePhrase.setOnClickListener {
                onDeleteClicked(phrase)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PhraseViewHolder {
        val binding = ItemSavedPhraseBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return PhraseViewHolder(binding)
    }

    override fun onBindViewHolder(holder: PhraseViewHolder, position: Int) {
        holder.bind(getItem(position))
    }
}
